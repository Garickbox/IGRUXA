package com.garickbox.igruxa.net

import java.io.ByteArrayOutputStream

/**
 * Forces H.264 SPS VUI bitstream_restriction_flag=1 with max_num_reorder_frames=0
 * so Android TV MediaCodec decoders output frames immediately without 16-frame DPB delay.
 */
object H264LowLatencySps {

    fun patchAnnexBConfig(annexB: ByteArray): ByteArray {
        if (annexB.size < 6) return annexB
        return runCatching { patchAnnexBInternal(annexB, onlyIfSpsPresent = false) }.getOrDefault(annexB)
    }

    fun patchKeyframeAnnexBIfContainsSps(annexB: ByteArray): ByteArray {
        if (annexB.size < 8) return annexB
        return runCatching { patchAnnexBInternal(annexB, onlyIfSpsPresent = true) }.getOrDefault(annexB)
    }

    private fun patchAnnexBInternal(annexB: ByteArray, onlyIfSpsPresent: Boolean): ByteArray {
        val units = splitAnnexB(annexB)
        if (units.isEmpty()) return annexB
        if (onlyIfSpsPresent && units.none { it.nal.isNotEmpty() && (it.nal[0].toInt() and 0x1F) == 7 }) {
            return annexB
        }
        var changed = false
        val out = ByteArrayOutputStream(annexB.size + 16)
        for (u in units) {
            out.write(u.startCode)
            if (u.nal.isNotEmpty() && (u.nal[0].toInt() and 0x1F) == 7) {
                val patched = patchSpsNal(u.nal)
                if (!patched.contentEquals(u.nal)) changed = true
                out.write(patched)
            } else {
                out.write(u.nal)
            }
        }
        return if (changed) out.toByteArray() else annexB
    }

    private data class AnnexBUnit(val startCode: ByteArray, val nal: ByteArray)

    private fun splitAnnexB(data: ByteArray): List<AnnexBUnit> {
        val positions = mutableListOf<Pair<Int, Int>>() // startCodeOffset, startCodeLen
        var i = 0
        while (i + 2 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (data[i + 2] == 1.toByte()) {
                    positions += i to 3
                    i += 3
                    continue
                } else if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    positions += i to 4
                    i += 4
                    continue
                }
            }
            i++
        }
        if (positions.isEmpty()) return emptyList()
        val res = ArrayList<AnnexBUnit>(positions.size)
        for (idx in positions.indices) {
            val (scOff, scLen) = positions[idx]
            val nalStart = scOff + scLen
            val nalEnd = if (idx + 1 < positions.size) positions[idx + 1].first else data.size
            if (nalStart <= nalEnd) {
                res += AnnexBUnit(
                    startCode = data.copyOfRange(scOff, nalStart),
                    nal = data.copyOfRange(nalStart, nalEnd)
                )
            }
        }
        return res
    }

    private fun patchSpsNal(nal: ByteArray): ByteArray {
        if (nal.size < 4) return nal
        val header = nal[0]
        val rbsp = unescapeRbsp(nal, 1, nal.size)
        if (rbsp.size < 3) return nal
        val r = BitReader(rbsp)

        val profileIdc = r.readBits(8)
        r.readBits(16) // constraint_flags + reserved_zero_2bits + level_idc
        r.readUe() // seq_parameter_set_id

        if (profileIdc in intArrayOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
            val chroma = r.readUe()
            if (chroma == 3) r.readBit()
            r.readUe() // bit_depth_luma_minus8
            r.readUe() // bit_depth_chroma_minus8
            r.readBit() // qpprime_y_zero_transform_bypass_flag
            if (r.readBit() == 1) {
                val cnt = if (chroma == 3) 12 else 8
                for (i in 0 until cnt) {
                    if (r.readBit() == 1) {
                        skipScalingList(r, if (i < 6) 16 else 64)
                    }
                }
            }
        }

        r.readUe() // log2_max_frame_num_minus4
        val pocType = r.readUe()
        when (pocType) {
            0 -> r.readUe()
            1 -> {
                r.readBit()
                r.readSe()
                r.readSe()
                val numRefFramesInPoc = r.readUe().coerceIn(0, 256)
                for (i in 0 until numRefFramesInPoc) r.readSe()
            }
        }

        val maxNumRefFrames = r.readUe().coerceIn(0, 16)
        r.readBit() // gaps_in_frame_num_value_allowed_flag
        r.readUe() // pic_width_in_mbs_minus1
        r.readUe() // pic_height_in_map_units_minus1
        if (r.readBit() == 0) r.readBit() // mb_adaptive_frame_field_flag
        r.readBit() // direct_8x8_inference_flag
        if (r.readBit() == 1) {
            repeat(4) { r.readUe() }
        }

        val vuiFlagBitPos = r.bitPos
        val vuiPresent = r.readBit()
        val w = BitWriter()
        if (vuiPresent == 0) {
            copyBits(rbsp, vuiFlagBitPos, w)
            w.writeBit(1) // vui_parameters_present_flag = 1
            w.writeBits(0, 8) // aspect..pic_struct flags = 0
        } else {
            if (r.readBit() == 1) { // aspect_ratio_info_present_flag
                if (r.readBits(8) == 255) r.readBits(32)
            }
            if (r.readBit() == 1) r.readBit() // overscan
            if (r.readBit() == 1) { // video_signal_type
                r.readBits(4)
                if (r.readBit() == 1) r.readBits(24)
            }
            if (r.readBit() == 1) { // chroma_loc_info
                r.readUe()
                r.readUe()
            }
            if (r.readBit() == 1) { // timing_info
                r.readBits(32)
                r.readBits(32)
                r.readBit()
            }
            val nalHrd = r.readBit()
            if (nalHrd == 1) skipHrd(r)
            val vclHrd = r.readBit()
            if (vclHrd == 1) skipHrd(r)
            if (nalHrd == 1 || vclHrd == 1) r.readBit()
            r.readBit() // pic_struct_present_flag
            val bsrFlagBitPos = r.bitPos
            copyBits(rbsp, bsrFlagBitPos, w)
        }

        // Write bitstream_restriction_flag=1, max_num_reorder_frames=0, max_dec_frame_buffering=max(1, maxNumRefFrames)
        w.writeBit(1) // bitstream_restriction_flag
        w.writeBit(1) // motion_vectors_over_pic_boundaries_flag
        w.writeUe(0) // max_bytes_per_pic_denom
        w.writeUe(0) // max_bits_per_mb_denom
        w.writeUe(15) // log2_max_mv_length_horizontal
        w.writeUe(15) // log2_max_mv_length_vertical
        w.writeUe(0) // max_num_reorder_frames = 0 (no DPB reordering stall)
        w.writeUe(maxOf(1, maxNumRefFrames)) // max_dec_frame_buffering

        val newRbsp = w.finishRbsp()
        val escaped = escapeRbsp(newRbsp)
        return ByteArray(1 + escaped.size).also {
            it[0] = header
            System.arraycopy(escaped, 0, it, 1, escaped.size)
        }
    }

    private fun skipScalingList(r: BitReader, size: Int) {
        var lastScale = 8
        var nextScale = 8
        for (i in 0 until size) {
            if (nextScale != 0) {
                val delta = r.readSe()
                nextScale = (lastScale + delta + 256) % 256
            }
            lastScale = if (nextScale == 0) lastScale else nextScale
        }
    }

    private fun skipHrd(r: BitReader) {
        val cpbCntMinus1 = r.readUe().coerceIn(0, 31)
        r.readBits(8) // bit_rate_scale + cpb_size_scale
        for (i in 0..cpbCntMinus1) {
            r.readUe()
            r.readUe()
            r.readBit()
        }
        r.readBits(20) // initial_cpb_removal..time_offset_length
    }

    private fun copyBits(rbsp: ByteArray, bitCount: Int, w: BitWriter) {
        for (i in 0 until bitCount) {
            val bit = (rbsp[i ushr 3].toInt() ushr (7 - (i and 7))) and 1
            w.writeBit(bit)
        }
    }

    private fun unescapeRbsp(src: ByteArray, from: Int, to: Int): ByteArray {
        val out = ByteArrayOutputStream(to - from)
        var zeros = 0
        for (i in from until to) {
            val b = src[i].toInt() and 0xFF
            if (zeros == 2 && b == 3) {
                zeros = 0
                continue
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private fun escapeRbsp(rbsp: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(rbsp.size + 4)
        var zeros = 0
        for (raw in rbsp) {
            val b = raw.toInt() and 0xFF
            if (zeros == 2 && b <= 3) {
                out.write(3)
                zeros = 0
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class BitReader(private val data: ByteArray) {
        var bitPos = 0
            private set

        fun readBit(): Int {
            if (bitPos >= data.size * 8) error("SPS bit EOF")
            val b = (data[bitPos ushr 3].toInt() ushr (7 - (bitPos and 7))) and 1
            bitPos++
            return b
        }

        fun readBits(n: Int): Int {
            var v = 0
            for (i in 0 until n) v = (v shl 1) or readBit()
            return v
        }

        fun readUe(): Int {
            var zeros = 0
            while (readBit() == 0) {
                zeros++
                if (zeros > 30) error("SPS ue overflow")
            }
            if (zeros == 0) return 0
            return ((1 shl zeros) - 1) + readBits(zeros)
        }

        fun readSe(): Int {
            val u = readUe()
            return if ((u and 1) != 0) (u + 1) ushr 1 else -(u ushr 1)
        }
    }

    private class BitWriter {
        private val bits = ArrayList<Int>(256)

        fun writeBit(bit: Int) {
            bits.add(if (bit != 0) 1 else 0)
        }

        fun writeBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                writeBit((value ushr i) and 1)
            }
        }

        fun writeUe(value: Int) {
            val v = value + 1
            var len = 0
            var t = v
            while (t > 0) {
                len++
                t = t ushr 1
            }
            val zeros = len - 1
            for (i in 0 until zeros) writeBit(0)
            writeBits(v, len)
        }

        fun finishRbsp(): ByteArray {
            writeBit(1)
            while (bits.size % 8 != 0) writeBit(0)
            val out = ByteArray(bits.size / 8)
            for (i in out.indices) {
                var byte = 0
                for (j in 0 until 8) {
                    byte = (byte shl 1) or bits[i * 8 + j]
                }
                out[i] = byte.toByte()
            }
            return out
        }
    }
}
