package com.garickbox.igruxa.rom

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pure-Kotlin streaming ISO9660 builder tailored for Play! (PS2):
 * - Writes PVD + Volume Terminator at LBA 16..17
 * - Writes L-Path & M-Path tables matching ISO9660::GetFileRecord
 * - Stretches the last directory entry per sector when spanning >1 sector so
 *   Play!'s CISO9660::GetFileRecordFromDirectory (which breaks on length == 0)
 *   seamlessly reads large directories.
 * - Streams file contents in 256 KB blocks so 4+ GB PS2 games never OOM.
 */
object Iso9660Builder {
    private const val SECTOR_SIZE = 2048
    private const val MAX_ISO_BYTES = 4_294_965_248L

    data class SourceFile(
        val relativePath: String,
        val sizeBytes: Long,
        val openStream: () -> InputStream
    )

    private class DirNode(
        val name: String,
        val parent: DirNode?
    ) {
        val children = linkedMapOf<String, DirNode>()
        val files = mutableListOf<FileNode>()
        var pathTableIndex: Int = 1
        var startLba: Int = 0
        var byteLength: Int = SECTOR_SIZE
        var sectorCount: Int = 1
        var encodedSectors: ByteArray = ByteArray(0)
    }

    private class FileNode(
        val isoName: String,
        val source: SourceFile,
        var startLba: Int = 0
    )

    fun build(
        outIsoFile: File,
        entries: List<SourceFile>,
        volumeLabel: String = "PS2_GAME",
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null
    ) {
        val totalPayload = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        if (totalPayload > MAX_ISO_BYTES - 1024L * 1024L) {
            error("Папка превышает лимит 4 ГБ для ISO9660. Сконвертируй игру в .iso / .chd на ПК.")
        }

        val root = DirNode("", null)
        for (src in entries) {
            val cleanRel = src.relativePath.replace('\\', '/').trim('/')
            if (cleanRel.isBlank()) continue
            val parts = cleanRel.split('/').filter { it.isNotBlank() }
            if (parts.isEmpty()) continue
            var cur = root
            for (i in 0 until parts.size - 1) {
                val seg = parts[i].uppercase(Locale.US)
                cur = cur.children.getOrPut(seg) { DirNode(seg, cur) }
            }
            val rawName = parts.last().uppercase(Locale.US)
            val isoName = if (rawName.endsWith(";1")) rawName else "$rawName;1"
            cur.files += FileNode(isoName, src)
        }

        // Breadth-first order for Path Table (1-based index)
        val dirs = mutableListOf<DirNode>()
        val bfs = ArrayDeque<DirNode>()
        bfs.add(root)
        while (bfs.isNotEmpty()) {
            val d = bfs.removeFirst()
            d.pathTableIndex = dirs.size + 1
            dirs += d
            d.children.values.sortedBy { it.name }.forEach { bfs.add(it) }
        }

        // First compute exact directory sizes & Path Tables
        for (d in dirs) {
            d.sectorCount = measureDirSectors(d)
            d.byteLength = d.sectorCount * SECTOR_SIZE
        }
        val lPathBytes = buildPathTable(dirs, bigEndian = false, lbaZero = true)
        val pathTableSectors = ((lPathBytes.size + SECTOR_SIZE - 1) / SECTOR_SIZE).coerceAtLeast(1)

        var cursorLba = 18 // 0..15 system area, 16 PVD, 17 terminator
        val lPathLba = cursorLba
        cursorLba += pathTableSectors
        val mPathLba = cursorLba
        cursorLba += pathTableSectors

        for (d in dirs) {
            d.startLba = cursorLba
            cursorLba += d.sectorCount
        }
        for (d in dirs) {
            val sortedFiles = d.files.sortedBy { it.isoName }
            d.files.clear()
            d.files.addAll(sortedFiles)
            for (f in sortedFiles) {
                f.startLba = cursorLba
                val secs = ((f.source.sizeBytes + SECTOR_SIZE - 1) / SECTOR_SIZE).toInt().coerceAtLeast(1)
                cursorLba += secs
            }
        }
        val totalVolumeSectors = cursorLba

        val finalLPath = buildPathTable(dirs, bigEndian = false, lbaZero = false)
        val finalMPath = buildPathTable(dirs, bigEndian = true, lbaZero = false)
        for (d in dirs) {
            d.encodedSectors = encodeDirectory(d)
        }

        val pvd = buildPvdSector(
            volumeLabel = volumeLabel,
            totalVolumeSectors = totalVolumeSectors,
            pathTableSize = finalLPath.size,
            lPathLba = lPathLba,
            mPathLba = mPathLba,
            root = root
        )
        val terminator = ByteArray(SECTOR_SIZE).apply {
            this[0] = 255.toByte()
            "CD001".toByteArray(Charsets.US_ASCII).copyInto(this, 1)
            this[6] = 1
        }

        val copyBuf = ByteArray(256 * 1024)
        var writtenPayload = 0L
        FileOutputStream(outIsoFile).use { out ->
            // LBA 0..15: blank system area
            val zeroSector = ByteArray(SECTOR_SIZE)
            repeat(16) { out.write(zeroSector) }
            // LBA 16: PVD, LBA 17: Terminator
            out.write(pvd)
            out.write(terminator)
            // LBA lPath / mPath
            writePaddedToSectors(out, finalLPath, pathTableSectors)
            writePaddedToSectors(out, finalMPath, pathTableSectors)
            // Directories
            for (d in dirs) {
                out.write(d.encodedSectors)
            }
            // File extents
            for (d in dirs) {
                for (f in d.files) {
                    var fileBytesWritten = 0L
                    f.source.openStream().use { inp ->
                        while (true) {
                            val n = inp.read(copyBuf)
                            if (n <= 0) break
                            out.write(copyBuf, 0, n)
                            fileBytesWritten += n
                            writtenPayload += n
                            onProgress?.invoke(writtenPayload, totalPayload)
                        }
                    }
                    val padRem = (SECTOR_SIZE - (fileBytesWritten % SECTOR_SIZE).toInt()) % SECTOR_SIZE
                    val extraEmpty = if (fileBytesWritten == 0L) SECTOR_SIZE else padRem
                    if (extraEmpty > 0) {
                        out.write(zeroSector, 0, extraEmpty)
                    }
                }
            }
        }
    }

    private fun writePaddedToSectors(out: FileOutputStream, bytes: ByteArray, sectors: Int) {
        out.write(bytes)
        val total = sectors * SECTOR_SIZE
        val rem = total - bytes.size
        if (rem > 0) {
            out.write(ByteArray(rem))
        }
    }

    private fun dirRecordLength(nameBytesLen: Int): Int {
        val base = 33 + nameBytesLen
        return if ((base and 1) == 1) base + 1 else base
    }

    private fun collectRawDirRecords(d: DirNode, includeLba: Boolean): List<ByteArray> {
        val list = mutableListOf<ByteArray>()
        val parentDir = d.parent ?: d
        list += buildDirRecord(
            nameBytes = byteArrayOf(0x00),
            lba = if (includeLba) d.startLba else 0,
            size = if (includeLba) d.byteLength else 0,
            isDir = true
        )
        list += buildDirRecord(
            nameBytes = byteArrayOf(0x01),
            lba = if (includeLba) parentDir.startLba else 0,
            size = if (includeLba) parentDir.byteLength else 0,
            isDir = true
        )
        for (sub in d.children.values.sortedBy { it.name }) {
            list += buildDirRecord(
                nameBytes = sub.name.toByteArray(Charsets.ISO_8859_1),
                lba = if (includeLba) sub.startLba else 0,
                size = if (includeLba) sub.byteLength else 0,
                isDir = true
            )
        }
        for (f in d.files.sortedBy { it.isoName }) {
            list += buildDirRecord(
                nameBytes = f.isoName.toByteArray(Charsets.ISO_8859_1),
                lba = if (includeLba) f.startLba else 0,
                size = f.source.sizeBytes.toInt(),
                isDir = false
            )
        }
        return list
    }

    private fun measureDirSectors(d: DirNode): Int {
        val recs = collectRawDirRecords(d, includeLba = false)
        var sector = 1
        var off = 0
        for (r in recs) {
            if (off + r.size > SECTOR_SIZE) {
                sector++
                off = 0
            }
            off += r.size
        }
        return sector
    }

    private fun encodeDirectory(d: DirNode): ByteArray {
        val recs = collectRawDirRecords(d, includeLba = true)
        val out = ByteArray(d.sectorCount * SECTOR_SIZE)
        var sectorIdx = 0
        var offInSector = 0
        var prevOffset = -1
        for (r in recs) {
            if (offInSector + r.size > SECTOR_SIZE) {
                val gap = SECTOR_SIZE - offInSector
                if (prevOffset >= 0 && (out[prevOffset].toInt() and 0xFF) + gap <= 254) {
                    // Stretch previous record length to end of sector so Play! skips sector padding cleanly
                    out[prevOffset] = ((out[prevOffset].toInt() and 0xFF) + gap).toByte()
                }
                sectorIdx++
                offInSector = 0
                prevOffset = -1
            }
            val absOff = sectorIdx * SECTOR_SIZE + offInSector
            r.copyInto(out, absOff)
            prevOffset = absOff
            offInSector += r.size
        }
        return out
    }

    private fun buildDirRecord(nameBytes: ByteArray, lba: Int, size: Int, isDir: Boolean): ByteArray {
        val len = dirRecordLength(nameBytes.size).coerceAtMost(254)
        val buf = ByteArray(len)
        buf[0] = len.toByte()
        buf[1] = 0
        putBothEndian32(buf, 2, lba)
        putBothEndian32(buf, 10, size)
        // Recording date (years since 1900 = 126 -> 2026)
        buf[18] = 126
        buf[19] = 1
        buf[20] = 1
        buf[21] = 0
        buf[22] = 0
        buf[23] = 0
        buf[24] = 0
        buf[25] = if (isDir) 0x02 else 0x00
        buf[26] = 0
        buf[27] = 0
        putBothEndian16(buf, 28, 1)
        buf[32] = nameBytes.size.toByte()
        nameBytes.copyInto(buf, 33)
        return buf
    }

    private fun buildPathTable(dirs: List<DirNode>, bigEndian: Boolean, lbaZero: Boolean): ByteArray {
        val baos = ByteArrayOutputStream()
        for (d in dirs) {
            val nameBytes = if (d.parent == null) byteArrayOf(0x00) else d.name.toByteArray(Charsets.ISO_8859_1)
            baos.write(nameBytes.size and 0xFF)
            baos.write(0)
            val lba = if (lbaZero) 0 else d.startLba
            val pIdx = d.parent?.pathTableIndex ?: 1
            val bb = ByteBuffer.allocate(6).order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
            bb.putInt(lba)
            bb.putShort(pIdx.toShort())
            baos.write(bb.array())
            baos.write(nameBytes)
            if ((nameBytes.size and 1) == 1) baos.write(0)
        }
        return baos.toByteArray()
    }

    private fun buildPvdSector(
        volumeLabel: String,
        totalVolumeSectors: Int,
        pathTableSize: Int,
        lPathLba: Int,
        mPathLba: Int,
        root: DirNode
    ): ByteArray {
        val s = ByteArray(SECTOR_SIZE) { ' '.code.toByte() }
        s[0] = 1
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(s, 1)
        s[6] = 1
        s[7] = 0
        val cleanVol = volumeLabel.uppercase(Locale.US).replace(Regex("[^A-Z0-9_]"), "_").take(32)
        cleanVol.toByteArray(Charsets.US_ASCII).copyInto(s, 40)
        // Zero unused reserved fields before writing numeric header fields
        for (i in 72 until 190) s[i] = 0
        for (i in 800 until SECTOR_SIZE) s[i] = 0
        putBothEndian32(s, 80, totalVolumeSectors)
        putBothEndian16(s, 120, 1)
        putBothEndian16(s, 124, 1)
        putBothEndian16(s, 128, SECTOR_SIZE)
        putBothEndian32(s, 132, pathTableSize)
        ByteBuffer.wrap(s, 140, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(lPathLba)
        ByteBuffer.wrap(s, 148, 4).order(ByteOrder.BIG_ENDIAN).putInt(mPathLba)
        val rootRec = buildDirRecord(byteArrayOf(0x00), root.startLba, root.byteLength, true)
        rootRec.copyInto(s, 156)
        s[881] = 1
        return s
    }

    private fun putBothEndian32(buf: ByteArray, off: Int, value: Int) {
        ByteBuffer.wrap(buf, off, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
        ByteBuffer.wrap(buf, off + 4, 4).order(ByteOrder.BIG_ENDIAN).putInt(value)
    }

    private fun putBothEndian16(buf: ByteArray, off: Int, value: Int) {
        ByteBuffer.wrap(buf, off, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort())
        ByteBuffer.wrap(buf, off + 2, 2).order(ByteOrder.BIG_ENDIAN).putShort(value.toShort())
    }
}
