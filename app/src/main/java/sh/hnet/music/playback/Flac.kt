package sh.hnet.music.playback

import java.nio.ByteBuffer

/**
 * The stream's STREAMINFO: what every frame of it is decoded into. FLAC is decoded by Music itself (owner's decision
 * 12.12.2026, GH #2): Samsung's decoder (c2.sec.flac.decoder) says it outputs float, as Music asks, but for 16-bit
 * files it writes 16-bit integers – read as float they play twice as fast, as loud noise. Written from the format's
 * specification (RFC 9639), pure Kotlin, JVM-tested bit for bit against ffmpeg's decoder.
 */
class FlacStreamInfo private constructor(
    val minBlockSize: Int,
    val maxBlockSize: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
) {
    /** Bytes per sample of the decoder's output: up to 16 bits → 2, up to 24 → 3, more → 4 (narrower samples moved to the top). */
    val outputBytes: Int get() = when {
        bitsPerSample <= 16 -> 2
        bitsPerSample <= 24 -> 3
        else -> 4
    }

    companion object {
        private const val SIZE = 34

        /**
         * STREAMINFO as containers hand it on: after the "fLaC" marker and its block header (a FLAC or Ogg file,
         * Matroska), followed by other metadata blocks (MP4's dfLa box), or bare.
         */
        fun parse(data: ByteArray): FlacStreamInfo {
            var at = 0
            if (data.size >= 4 && data[0].toInt() == 'f'.code && data[1].toInt() == 'L'.code &&
                data[2].toInt() == 'a'.code && data[3].toInt() == 'C'.code
            ) at = 4
            if (data.size - at != SIZE) {
                if (data.size - at < 4 + SIZE) throw FlacException("STREAMINFO too short")
                if (data[at].toInt() and 0x7f != 0) throw FlacException("No STREAMINFO first")
                val length = ((data[at + 1].toInt() and 0xff) shl 16) or ((data[at + 2].toInt() and 0xff) shl 8) or (data[at + 3].toInt() and 0xff)
                if (length < SIZE) throw FlacException("STREAMINFO of $length bytes")
                at += 4
            }
            fun u8(i: Int) = data[at + i].toInt() and 0xff
            fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
            val info = FlacStreamInfo(
                minBlockSize = u16(0),
                maxBlockSize = u16(2),
                sampleRate = (u8(10) shl 12) or (u8(11) shl 4) or (u8(12) shr 4),
                channels = ((u8(12) shr 1) and 7) + 1,
                bitsPerSample = (((u8(12) and 1) shl 4) or (u8(13) shr 4)) + 1,
            )
            if (info.sampleRate == 0) throw FlacException("No sample rate")
            if (info.bitsPerSample < 4) throw FlacException("Bits per sample ${info.bitsPerSample}")
            if (info.maxBlockSize == 0) throw FlacException("No block size")
            return info
        }
    }
}

class FlacException(message: String) : Exception(message)

/** Decodes the frames of one stream; not thread-safe, one per decoder thread. */
class FlacDecoder(private val info: FlacStreamInfo) {
    private val channels = info.channels
    private val bytes = info.outputBytes
    private val up = bytes * 8 - info.bitsPerSample

    /** The decoded samples, channel by channel in FLAC's order; Long, as a side channel of 32-bit audio has 33 bits. */
    private var samples = Array(channels) { LongArray(0) }
    private var scratch = ByteArray(0)
    private val coefs = LongArray(MAX_LPC_ORDER)

    /** Where each of Android's channels comes from in the frame (see [ORDER]). */
    private val order = ORDER[channels - 1]

    /** The block size of the last frame whose header was read, damaged or not; 0 before any. */
    var headerBlockSize = 0
        private set

    /** The length in bytes of the last frame decoded, its CRC included. */
    var frameLength = 0
        private set

    /** Bytes of PCM [write] puts out for [samples] samples per channel. */
    fun outputSize(samples: Int) = samples * channels * bytes

    /**
     * Decodes the frame at [offset] (anything after it in [size] is left alone) and returns its samples per channel,
     * kept for [write]. Throws [FlacException] for a damaged frame: header or frame CRC wrong, a value the format
     * doesn't allow, or a frame of another stream (sample rate, channels or bits that differ from STREAMINFO).
     */
    fun decode(input: ByteArray, offset: Int, size: Int): Int {
        if (offset < 0 || size < 0 || offset > input.size - size) throw FlacException("Frame outside its buffer")
        headerBlockSize = 0
        val bits = Bits(input, offset, size)
        if (bits.read(15) != 0x7ffcL) throw FlacException("No frame sync")
        bits.skip(1) // blocking strategy: fixed or variable, the header reads the same
        val blockCode = bits.int(4)
        val rateCode = bits.int(4)
        val channelCode = bits.int(4)
        val sizeCode = bits.int(3)
        if (bits.int(1) != 0) throw FlacException("Reserved header bit")
        // The frame or sample number, coded as UTF-8 is (up to 36 bits): not needed to decode
        val first = bits.int(8)
        val more = when {
            first < 0x80 -> 0
            first and 0xe0 == 0xc0 -> 1
            first and 0xf0 == 0xe0 -> 2
            first and 0xf8 == 0xf0 -> 3
            first and 0xfc == 0xf8 -> 4
            first and 0xfe == 0xfc -> 5
            first == 0xfe -> 6
            else -> throw FlacException("Frame number")
        }
        repeat(more) { if (bits.int(8) and 0xc0 != 0x80) throw FlacException("Frame number") }
        val blockSize = when (blockCode) {
            0 -> throw FlacException("Reserved block size")
            1 -> 192
            in 2..5 -> 576 shl (blockCode - 2)
            6 -> bits.int(8) + 1
            7 -> bits.int(16) + 1
            else -> 256 shl (blockCode - 8)
        }
        val rate = when (rateCode) {
            0 -> info.sampleRate
            12 -> bits.int(8) * 1000
            13 -> bits.int(16)
            14 -> bits.int(16) * 10
            15 -> throw FlacException("Sample rate code 15")
            else -> RATES[rateCode]
        }
        val sampleBits = when (sizeCode) {
            0 -> info.bitsPerSample
            3 -> throw FlacException("Reserved sample size")
            else -> SAMPLE_BITS[sizeCode]
        }
        val frameChannels = when (channelCode) {
            in 0..7 -> channelCode + 1
            in 8..10 -> 2
            else -> throw FlacException("Reserved channel assignment")
        }
        val headerEnd = bits.bytes()
        if (bits.int(8) != crc8(input, offset, headerEnd)) throw FlacException("Header CRC")
        headerBlockSize = blockSize
        // Output is opened once per stream: a frame that would change its format can't be played in it
        if (rate != info.sampleRate || sampleBits != info.bitsPerSample || frameChannels != channels) {
            throw FlacException("Frame of another format")
        }
        if (samples[0].size < blockSize) samples = Array(channels) { LongArray(blockSize) }
        for (c in 0 until channels) {
            // The side channel of a pair is one bit wider
            val side = (channelCode == 8 || channelCode == 10) && c == 1 || channelCode == 9 && c == 0
            subframe(bits, samples[c], blockSize, sampleBits + if (side) 1 else 0)
        }
        bits.align()
        val frameEnd = bits.bytes()
        if (bits.int(16) != crc16(input, offset, frameEnd)) throw FlacException("Frame CRC")
        frameLength = frameEnd + 2
        decorrelate(channelCode, blockSize)
        return blockSize
    }

    /** The last decoded frame, interleaved in Android's order, little-endian, into [output] in one go. */
    fun write(output: ByteBuffer, n: Int) {
        val size = outputSize(n)
        if (scratch.size < size) scratch = ByteArray(size)
        var at = 0
        for (i in 0 until n) for (c in 0 until channels) {
            val v = (samples[order[c]][i] shl up).toInt()
            scratch[at] = v.toByte()
            scratch[at + 1] = (v shr 8).toByte()
            if (bytes >= 3) scratch[at + 2] = (v shr 16).toByte()
            if (bytes == 4) scratch[at + 3] = (v shr 24).toByte()
            at += bytes
        }
        output.put(scratch, 0, at)
    }

    /** One channel's subframe into [out]: constant, verbatim, fixed or LPC prediction, with wasted bits put back. */
    private fun subframe(bits: Bits, out: LongArray, n: Int, sampleBits: Int) {
        if (bits.int(1) != 0) throw FlacException("Subframe padding")
        val type = bits.int(6)
        val wasted = if (bits.int(1) == 1) bits.unary() + 1 else 0
        val width = sampleBits - wasted
        if (width < 1) throw FlacException("Wasted bits $wasted")
        when {
            type == 0 -> out.fill(bits.signed(width), 0, n)
            type == 1 -> for (i in 0 until n) out[i] = bits.signed(width)
            type in 8..12 -> {
                val order = type - 8
                if (order > n) throw FlacException("Order $order over block $n")
                for (i in 0 until order) out[i] = bits.signed(width)
                residuals(bits, out, n, order)
                fixed(out, n, order)
            }
            type >= 32 -> {
                val order = type - 31
                if (order > n) throw FlacException("Order $order over block $n")
                for (i in 0 until order) out[i] = bits.signed(width)
                val precision = bits.int(4) + 1
                if (precision == 16) throw FlacException("Coefficient precision")
                val shift = bits.signed(5).toInt()
                if (shift < 0) throw FlacException("Negative shift")
                for (j in 0 until order) coefs[j] = bits.signed(precision)
                residuals(bits, out, n, order)
                lpc(out, n, order, shift)
            }
            else -> throw FlacException("Reserved subframe type $type")
        }
        if (wasted > 0) for (i in 0 until n) out[i] = out[i] shl wasted
    }

    /**
     * The residuals after the [order] warm-up samples, in 2^p partitions, each with its own Rice parameter (4 bits,
     * or 5 with the second coding method) or, at the parameter's highest value, an escape: that many raw bits each.
     */
    private fun residuals(bits: Bits, out: LongArray, n: Int, order: Int) {
        val method = bits.int(2)
        if (method > 1) throw FlacException("Reserved residual coding")
        val parameterBits = if (method == 0) 4 else 5
        val escape = (1 shl parameterBits) - 1
        val partitionOrder = bits.int(4)
        val perPartition = n shr partitionOrder
        if (perPartition shl partitionOrder != n || perPartition < order) throw FlacException("Partition order $partitionOrder")
        var i = order
        for (p in 0 until (1 shl partitionOrder)) {
            val end = i + if (p == 0) perPartition - order else perPartition
            val k = bits.int(parameterBits)
            if (k == escape) {
                val raw = bits.int(5)
                if (raw == 0) {
                    out.fill(0, i, end)
                    i = end
                } else while (i < end) out[i++] = bits.signed(raw)
            } else while (i < end) {
                val u = (bits.unary().toLong() shl k) or bits.read(k)
                out[i++] = (u ushr 1) xor -(u and 1)
            }
        }
    }

    /** Fixed polynomial prediction of order 0–4: each sample is its residual plus the prediction from the samples before. */
    private fun fixed(s: LongArray, n: Int, order: Int) {
        when (order) {
            1 -> for (i in 1 until n) s[i] += s[i - 1]
            2 -> for (i in 2 until n) s[i] += 2 * s[i - 1] - s[i - 2]
            3 -> for (i in 3 until n) s[i] += 3 * s[i - 1] - 3 * s[i - 2] + s[i - 3]
            4 -> for (i in 4 until n) s[i] += 4 * s[i - 1] - 6 * s[i - 2] + 4 * s[i - 3] - s[i - 4]
        }
    }

    /** Linear prediction: the quantized coefficients over the [order] samples before, shifted down by [shift]. */
    private fun lpc(s: LongArray, n: Int, order: Int, shift: Int) {
        for (i in order until n) {
            var sum = 0L
            for (j in 0 until order) sum += coefs[j] * s[i - 1 - j]
            s[i] += sum shr shift
        }
    }

    /** Left and right from a stereo pair coded as one of them and their difference, or as mid and side. */
    private fun decorrelate(channelCode: Int, n: Int) {
        if (channelCode < 8) return
        val a = samples[0]
        val b = samples[1]
        when (channelCode) {
            8 -> for (i in 0 until n) b[i] = a[i] - b[i]
            9 -> for (i in 0 until n) a[i] += b[i]
            10 -> for (i in 0 until n) {
                val side = b[i]
                val mid = (a[i] shl 1) or (side and 1)
                a[i] = (mid + side) shr 1
                b[i] = (mid - side) shr 1
            }
        }
    }

    /** Big-endian bits of a frame; reading past its end is a damaged frame. */
    private class Bits(private val data: ByteArray, private val offset: Int, size: Int) {
        private var position = offset.toLong() * 8
        private val end = (offset.toLong() + size) * 8

        /** The next [count] bits (0–57), unsigned. */
        fun read(count: Int): Long {
            if (count == 0) return 0
            if (position + count > end) throw FlacException("Past the frame's end")
            val at = (position ushr 3).toInt()
            val skip = (position and 7).toInt()
            val needed = (skip + count + 7) ushr 3
            var value = 0L
            for (i in 0 until needed) value = (value shl 8) or (data[at + i].toLong() and 0xff)
            position += count
            return (value ushr (needed * 8 - skip - count)) and ((1L shl count) - 1)
        }

        fun int(count: Int): Int = read(count).toInt()

        /** The next [count] bits (1–57) as a two's complement number. */
        fun signed(count: Int): Long = (read(count) shl (64 - count)) shr (64 - count)

        /** The zeros before the next one bit, which is read too. */
        fun unary(): Int {
            var zeros = 0
            while (true) {
                if (position >= end) throw FlacException("Past the frame's end")
                val skip = (position and 7).toInt()
                val left = (data[(position ushr 3).toInt()].toInt() shl skip) and 0xff
                if (left != 0) {
                    val z = Integer.numberOfLeadingZeros(left) - 24
                    position += z + 1
                    return zeros + z
                }
                zeros += 8 - skip
                position += 8 - skip
            }
        }

        fun skip(count: Int) {
            if (position + count > end) throw FlacException("Past the frame's end")
            position += count
        }

        fun align() {
            position = (position + 7) and 7L.inv()
            if (position > end) throw FlacException("Past the frame's end")
        }

        /** Whole bytes read from the frame's start. */
        fun bytes(): Int = ((position ushr 3) - offset).toInt()
    }

    private companion object {
        /** Linear prediction's highest order (the subframe type's 5 bits, plus one). */
        const val MAX_LPC_ORDER = 32

        val RATES = intArrayOf(0, 88200, 176400, 192000, 8000, 16000, 22050, 24000, 32000, 44100, 48000, 96000)
        val SAMPLE_BITS = intArrayOf(0, 8, 12, 0, 16, 20, 24, 32)

        /**
         * Android's channel order (Media3: FL FR FC LFE BL BR BC / SL SR by channel count) from FLAC's: the same up to
         * six channels and for eight (FL FR FC LFE BL BR SL SR); seven are FL FR FC LFE BC SL SR in FLAC, where
         * Android has FL FR FC LFE BL BR BC – the side pair goes to the back pair's place.
         */
        val ORDER = arrayOf(
            intArrayOf(0),
            intArrayOf(0, 1),
            intArrayOf(0, 1, 2),
            intArrayOf(0, 1, 2, 3),
            intArrayOf(0, 1, 2, 3, 4),
            intArrayOf(0, 1, 2, 3, 4, 5),
            intArrayOf(0, 1, 2, 3, 5, 6, 4),
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
        )

        private val CRC8 = IntArray(256) { byte ->
            var crc = byte
            repeat(8) { crc = if (crc and 0x80 != 0) (crc shl 1) xor 0x07 else crc shl 1 }
            crc and 0xff
        }

        private val CRC16 = IntArray(256) { byte ->
            var crc = byte shl 8
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x8005 else crc shl 1 }
            crc and 0xffff
        }

        /** CRC-8 (polynomial x^8 + x^2 + x + 1) of the frame header. */
        fun crc8(data: ByteArray, offset: Int, length: Int): Int {
            var crc = 0
            for (i in offset until offset + length) crc = CRC8[crc xor (data[i].toInt() and 0xff)]
            return crc
        }

        /** CRC-16 (polynomial x^16 + x^15 + x^2 + 1) of the whole frame before it. */
        fun crc16(data: ByteArray, offset: Int, length: Int): Int {
            var crc = 0
            for (i in offset until offset + length) crc = ((crc shl 8) xor CRC16[(crc shr 8) xor (data[i].toInt() and 0xff)]) and 0xffff
            return crc
        }
    }
}
