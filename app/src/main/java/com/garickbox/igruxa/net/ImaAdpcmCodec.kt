package com.garickbox.igruxa.net

/**
 * Zero-latency 4-bit IMA-ADPCM audio codec for low-bitrate retro game streaming over Wi-Fi.
 * Downmixes 44.1 kHz 16-bit stereo PCM capture into 44.1 kHz 4-bit mono ADPCM (~178 kbps, 8x smaller
 * than raw 1.41 Mbps stereo PCM) while keeping full high-frequency clarity and 0 ms framing delay.
 *
 * Packet layout:
 *  [0..1] big-endian signed Short: initial predictor
 *  [2]    Byte: initial step index (0..88)
 *  [3]    Byte: flags (bit 0 = odd sample count)
 *  [4..]  packed 4-bit nibbles (sample 0 = low nibble, sample 1 = high nibble)
 */
object ImaAdpcmCodec {

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    class EncoderState {
        var predictor: Int = 0
        var stepIndex: Int = 0
    }

    fun encodeStereoPcmToMonoAdpcm(
        pcmStereoBytes: ByteArray,
        length: Int,
        state: EncoderState
    ): ByteArray {
        val sampleCount = length / 4
        if (sampleCount <= 0) return ByteArray(0)

        val payloadBytes = (sampleCount + 1) / 2
        val out = ByteArray(4 + payloadBytes)
        var predictor = state.predictor.coerceIn(-32768, 32767)
        var stepIndex = state.stepIndex.coerceIn(0, 88)

        out[0] = ((predictor shr 8) and 0xFF).toByte()
        out[1] = (predictor and 0xFF).toByte()
        out[2] = stepIndex.toByte()
        out[3] = (sampleCount and 1).toByte()

        var outPos = 4
        var currentByte = 0
        for (i in 0 until sampleCount) {
            val base = i * 4
            val left = (pcmStereoBytes[base].toInt() and 0xFF) or (pcmStereoBytes[base + 1].toInt() shl 8)
            val right = (pcmStereoBytes[base + 2].toInt() and 0xFF) or (pcmStereoBytes[base + 3].toInt() shl 8)
            val sample = (left + right) shr 1

            val step = STEP_TABLE[stepIndex]
            var diff = sample - predictor
            var nibble = 0
            if (diff < 0) {
                nibble = 8
                diff = -diff
            }
            var vpdiff = step shr 3
            if (diff >= step) {
                nibble = nibble or 4
                diff -= step
                vpdiff += step
            }
            val step2 = step shr 1
            if (diff >= step2) {
                nibble = nibble or 2
                diff -= step2
                vpdiff += step2
            }
            val step4 = step shr 2
            if (diff >= step4) {
                nibble = nibble or 1
                vpdiff += step4
            }

            predictor = if ((nibble and 8) != 0) predictor - vpdiff else predictor + vpdiff
            predictor = predictor.coerceIn(-32768, 32767)
            stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, 88)

            if ((i and 1) == 0) {
                currentByte = nibble and 0x0F
            } else {
                out[outPos++] = (currentByte or ((nibble and 0x0F) shl 4)).toByte()
            }
        }
        if ((sampleCount and 1) != 0 && outPos < out.size) {
            out[outPos] = currentByte.toByte()
        }

        state.predictor = predictor
        state.stepIndex = stepIndex
        return out
    }

    fun decodeMonoAdpcmToPcm(packet: ByteArray, length: Int): ByteArray {
        if (length <= 4) return ByteArray(0)
        var predictor = (((packet[0].toInt() shl 8) or (packet[1].toInt() and 0xFF)).toShort()).toInt()
        var stepIndex = (packet[2].toInt() and 0xFF).coerceIn(0, 88)
        val oddFlag = packet[3].toInt() and 1
        val dataBytes = length - 4
        val sampleCount = (dataBytes * 2 - oddFlag).coerceAtLeast(0)
        if (sampleCount == 0) return ByteArray(0)

        val pcmOut = ByteArray(sampleCount * 2)
        var outPos = 0
        for (i in 0 until sampleCount) {
            val packed = packet[4 + (i ushr 1)].toInt() and 0xFF
            val nibble = if ((i and 1) == 0) (packed and 0x0F) else ((packed ushr 4) and 0x0F)

            val step = STEP_TABLE[stepIndex]
            var vpdiff = step shr 3
            if ((nibble and 4) != 0) vpdiff += step
            if ((nibble and 2) != 0) vpdiff += step shr 1
            if ((nibble and 1) != 0) vpdiff += step shr 2

            predictor = if ((nibble and 8) != 0) predictor - vpdiff else predictor + vpdiff
            predictor = predictor.coerceIn(-32768, 32767)
            stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, 88)

            pcmOut[outPos++] = (predictor and 0xFF).toByte()
            pcmOut[outPos++] = ((predictor shr 8) and 0xFF).toByte()
        }
        return pcmOut
    }
}
