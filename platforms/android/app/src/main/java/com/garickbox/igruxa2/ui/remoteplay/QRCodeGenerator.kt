package com.garickbox.igruxa2.ui.remoteplay

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.charset.StandardCharsets

/** Pure-Kotlin Byte-mode QR Code Generator (Versions 1..8, ECC Level L) -> zero external libs. */
object QRCodeGenerator {
    private val ECC_WORDS = intArrayOf(0, 7, 10, 15, 20, 26, 36, 40, 48)
    private val TOTAL_CODEWORDS = intArrayOf(0, 26, 44, 70, 100, 134, 172, 196, 242)
    private val ALIGN_POS = mapOf(
        2 to intArrayOf(6, 18),
        3 to intArrayOf(6, 22),
        4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30),
        6 to intArrayOf(6, 34),
        7 to intArrayOf(6, 22, 38),
        8 to intArrayOf(6, 24, 42),
    )

    fun generateBitmap(content: String, sizePx: Int = 512): Bitmap? {
        val data = content.toByteArray(StandardCharsets.UTF_8)
        val version = (1..8).firstOrNull { v ->
            val dataCap = TOTAL_CODEWORDS[v] - ECC_WORDS[v]
            (data.size + 3) <= dataCap
        } ?: return null

        val size = 17 + 4 * version
        val totalCw = TOTAL_CODEWORDS[version]
        val eccCw = ECC_WORDS[version]
        val dataCw = totalCw - eccCw

        val bits = ArrayList<Int>(dataCw * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(data.size, 8)
        for (b in data) pushBits(b.toInt() and 0xFF, 8)
        pushBits(0, minOf(4, dataCw * 8 - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        var pad = 0xEC
        while (bits.size < dataCw * 8) {
            pushBits(pad, 8)
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }

        val dataBytes = IntArray(dataCw) { idx ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[idx * 8 + b]
            v
        }
        val eccBytes = rsRemainder(dataBytes, rsDivisor(eccCw))
        val allCw = dataBytes + eccBytes

        val modules = Array(size) { BooleanArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }

        fun setFunc(x: Int, y: Int, black: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y][x] = black
                isFunc[y][x] = true
            }
        }

        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                val x = cx + dx; val y = cy + dy
                if (x in 0 until size && y in 0 until size) setFunc(x, y, dist != 2 && dist != 4)
            }
        }

        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        for (i in 0 until size) {
            if (!isFunc[6][i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunc[i][6]) setFunc(6, i, i % 2 == 0)
        }

        ALIGN_POS[version]?.let { pos ->
            for (ay in pos) for (ax in pos) {
                if ((ax == 6 && ay == 6) || (ax == 6 && ay > size - 10) || (ay == 6 && ax > size - 10)) continue
                for (dy in -2..2) for (dx in -2..2) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(ax + dx, ay + dy, dist != 1)
                }
            }
        }

        // Reserve format bits (mask 0 ECC L -> 0x77C4)
        for (i in 0..8) {
            if (i != 6) { setFunc(8, i, false); setFunc(i, 8, false) }
        }
        for (i in 0..7) setFunc(size - 1 - i, 8, false)
        for (i in 0..6) setFunc(8, size - 1 - i, false)
        setFunc(8, size - 8, true)

        // Place data bits
        var bitIdx = 0
        val totalBits = allCw.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunc[y][x] && bitIdx < totalBits) {
                        val cw = allCw[bitIdx ushr 3]
                        val bit = ((cw ushr (7 - (bitIdx and 7))) and 1) != 0
                        modules[y][x] = bit xor (((x + y) % 2) == 0) // Mask pattern 0
                        bitIdx++
                    }
                }
            }
            right -= 2
        }

        // Apply format bits for ECC-L + mask 0 (0b111011111000100 -> 0x77C4)
        val fmt = 0x77C4
        for (i in 0..5) setFunc(8, i, ((fmt ushr i) and 1) != 0)
        setFunc(8, 7, ((fmt ushr 6) and 1) != 0)
        setFunc(8, 8, ((fmt ushr 7) and 1) != 0)
        setFunc(7, 8, ((fmt ushr 8) and 1) != 0)
        for (i in 9..14) setFunc(14 - i, 8, ((fmt ushr i) and 1) != 0)
        for (i in 0..7) setFunc(size - 1 - i, 8, ((fmt ushr i) and 1) != 0)
        for (i in 8..14) setFunc(8, size - 15 + i, ((fmt ushr i) and 1) != 0)

        val quiet = 2
        val grid = size + quiet * 2
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val scale = sizePx.toFloat() / grid
        val pixels = IntArray(sizePx * sizePx) { Color.WHITE }
        for (py in 0 until sizePx) {
            val gy = (py / scale).toInt() - quiet
            if (gy !in 0 until size) continue
            for (px in 0 until sizePx) {
                val gx = (px / scale).toInt() - quiet
                if (gx in 0 until size && modules[gy][gx]) pixels[py * sizePx + px] = Color.BLACK
            }
        }
        bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        return bmp
    }

    private fun gfMul(a: Int, b: Int): Int {
        var r = 0
        var aa = a
        var bb = b
        for (i in 0 until 8) {
            if ((bb and 1) != 0) r = r xor aa
            val hi = (aa and 0x80) != 0
            aa = (aa shl 1) and 0xFF
            if (hi) aa = aa xor 0x1D
            bb = bb ushr 1
        }
        return r
    }

    private fun rsDivisor(degree: Int): IntArray {
        var result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in result.indices) {
                result[j] = gfMul(result[j], root)
                if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return result
    }

    private fun rsRemainder(data: IntArray, divisor: IntArray): IntArray {
        val rem = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in divisor.indices) rem[i] = rem[i] xor gfMul(divisor[i], factor)
        }
        return rem
    }
}
