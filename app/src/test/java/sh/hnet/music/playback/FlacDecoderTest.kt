package sh.hnet.music.playback

import androidx.media3.common.Format
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Bit for bit against ffmpeg: the files in resources/flac are synthetic signals ffmpeg encoded, vectors.txt holds the
 * SHA-256 of ffmpeg's own decode of each (gen.sh makes both). Covers 16, 24 and 32 bits, mono to eight channels
 * (seven in Android's order), every stereo coding, constant, verbatim, fixed and LPC subframes up to order 32,
 * partition orders up to 8, both Rice codings, wasted bits, every block size and sample rate code, and short last
 * frames. What ffmpeg's encoder never writes – variable block sizes, escaped partitions, 8, 12 and 20 bits – is in
 * frames built here.
 */
class FlacDecoderTest {
    private class Vector(val name: String, val bits: Int, val rate: Int, val channels: Int, val frames: Int, val sha256: String)

    private val vectors = javaClass.getResourceAsStream("/flac/vectors.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }.map {
        val f = it.split(' ')
        Vector(f[0], f[1].toInt(), f[2].toInt(), f[3].toInt(), f[4].toInt(), f[5])
    }

    private fun file(name: String) = FlacFile(javaClass.getResourceAsStream("/flac/$name.flac")!!.readBytes())

    @Test
    fun `every vector decodes exactly as ffmpeg decodes it`() {
        for (v in vectors) {
            val flac = file(v.name)
            val info = FlacStreamInfo.parse(flac.streamInfo)
            assertEquals(v.name, v.bits, info.bitsPerSample)
            assertEquals(v.name, v.channels, info.channels)
            assertEquals(v.name, v.rate, info.sampleRate)
            val decoder = FlacDecoder(info)
            val digest = MessageDigest.getInstance("SHA-256")
            val out = ByteBuffer.allocate(decoder.outputSize(info.maxBlockSize))
            var frames = 0
            var at = flac.framesStart
            while (at < flac.data.size) {
                val n = decoder.decode(flac.data, at, flac.data.size - at)
                out.clear()
                decoder.write(out, n)
                digest.update(out.array(), 0, out.position())
                frames += n
                at += decoder.frameLength
            }
            assertEquals(v.name, v.frames, frames)
            assertEquals(v.name, v.sha256, digest.digest().joinToString("") { "%02x".format(it) })
        }
    }

    @Test
    fun `STREAMINFO is found after the marker, before other blocks, or bare`() {
        val withMarker = file("s24_stereo_96k").streamInfo
        val bare = withMarker.copyOfRange(8, 42)
        // MP4's dfLa: the marker, STREAMINFO without the last-block flag, then a padding block
        val mp4 = byteArrayOf(0x66, 0x4c, 0x61, 0x43, 0, 0, 0, 34) + bare + byteArrayOf(0x81.toByte(), 0, 0, 4, 0, 0, 0, 0)
        for (data in listOf(withMarker, bare, mp4, withMarker.copyOfRange(4, 42))) {
            val info = FlacStreamInfo.parse(data)
            assertEquals(96000, info.sampleRate)
            assertEquals(2, info.channels)
            assertEquals(24, info.bitsPerSample)
            assertEquals(1024, info.maxBlockSize)
            assertEquals(3, info.outputBytes)
        }
        assertThrows(FlacException::class.java) { FlacStreamInfo.parse(bare.copyOf(30)) }
        // A block other than STREAMINFO first
        assertThrows(FlacException::class.java) { FlacStreamInfo.parse(byteArrayOf(0x66, 0x4c, 0x61, 0x43, 1, 0, 0, 34) + bare) }
    }

    @Test
    fun `a variable block size frame with escaped partitions`() {
        val info = FlacStreamInfo.parse(streamInfo(minBlock = 16, maxBlock = 4096, rate = 44100, channels = 1, bits = 16))
        // Sample number 128 (two bytes as UTF-8), block size 10 (8-bit code), rate and size from STREAMINFO
        val frame = frame(variable = true, blockCode = 6, rateCode = 0, channelCode = 0, sizeCode = 0, number = byteArrayOf(0xc2.toByte(), 0x80.toByte()), header = { it.bits(9, 8) }) {
            // Fixed order 2: warm-up 100, 103; partition order 1 (5 samples each), the first escaped with 5-bit raw
            // residuals, the second escaped with none (all zero)
            it.bits(0, 1); it.bits(8 + 2, 6); it.bits(0, 1)
            it.bits(100, 16); it.bits(103, 16)
            it.bits(0, 2); it.bits(1, 4)
            it.bits(15, 4); it.bits(5, 5); it.bits(1, 5); it.bits(-2L and 31, 5); it.bits(3, 5)
            it.bits(15, 4); it.bits(0, 5)
        }
        val residuals = longArrayOf(0, 0, 1, -2, 3, 0, 0, 0, 0, 0)
        val expected = LongArray(10)
        expected[0] = 100
        expected[1] = 103
        for (i in 2 until 10) expected[i] = residuals[i] + 2 * expected[i - 1] - expected[i - 2]
        assertArrayEquals(expected, decodeOne(info, frame, 2))
    }

    @Test
    fun `8, 12 and 20-bit samples go out moved to the top of 16 and 24 bits`() {
        // 8 bits, constant −3
        val eight = FlacStreamInfo.parse(streamInfo(16, 4096, 8000, 1, 8))
        val constant = frame(blockCode = 1, rateCode = 4, channelCode = 0, sizeCode = 1) {
            it.bits(0, 1); it.bits(0, 6); it.bits(0, 1); it.bits(-3L and 0xff, 8)
        }
        assertArrayEquals(LongArray(192) { -3L shl 8 }, decodeOne(eight, constant, 2))

        // 12 bits, LPC order 1 (coefficient 2 at 3 bits of precision, shift 1: the sample before), Rice with 5-bit parameters
        val twelve = FlacStreamInfo.parse(streamInfo(16, 4096, 16000, 1, 12))
        val residuals = intArrayOf(5, -7, 0, 12, -1, 3, -1000, 1999)
        val lpc = frame(blockCode = 6, rateCode = 5, channelCode = 0, sizeCode = 2, header = { it.bits(8, 8) }) {
            it.bits(0, 1); it.bits(32, 6); it.bits(0, 1)
            it.bits(-1000L and 0xfff, 12)
            it.bits(2, 4); it.bits(1, 5); it.bits(2, 3)
            it.bits(1, 2); it.bits(0, 4); it.bits(3, 5)
            for (r in residuals) it.rice(r.toLong(), 3)
        }
        val expected = LongArray(9)
        expected[0] = -1000
        for (i in 1 until 9) expected[i] = expected[i - 1] + residuals[i - 1]
        assertArrayEquals(expected.map { it shl 4 }.toLongArray(), decodeOne(twelve, lpc, 2))

        // 20 bits, verbatim stereo coded independently
        val twenty = FlacStreamInfo.parse(streamInfo(16, 4096, 48000, 2, 20))
        val left = longArrayOf(524287, -524288, 0, 1)
        val right = longArrayOf(-1, 2, -3, 4)
        val verbatim = frame(blockCode = 6, rateCode = 10, channelCode = 1, sizeCode = 5, header = { it.bits(3, 8) }) {
            for (channel in listOf(left, right)) {
                it.bits(0, 1); it.bits(1, 6); it.bits(0, 1)
                for (s in channel) it.bits(s and 0xfffff, 20)
            }
        }
        val interleaved = LongArray(8) { (if (it % 2 == 0) left else right)[it / 2] shl 4 }
        assertArrayEquals(interleaved, decodeOne(twenty, verbatim, 3))
    }

    @Test
    fun `a damaged frame, one of another format or a reserved value is an error`() {
        val info = FlacStreamInfo.parse(streamInfo(16, 4096, 8000, 1, 8))
        fun constant(rateCode: Int = 4, sizeCode: Int = 1, channelCode: Int = 0, subframe: Int = 0) =
            frame(blockCode = 1, rateCode = rateCode, channelCode = channelCode, sizeCode = sizeCode) {
                repeat(if (channelCode == 1) 2 else 1) { _ -> it.bits(0, 1); it.bits(subframe.toLong(), 6); it.bits(0, 1); it.bits(1, 8) }
            }
        decodeOne(info, constant(), 2)
        val good = constant()
        for (i in good.indices) {
            val bad = good.copyOf()
            bad[i] = (bad[i].toInt() xor 0x10).toByte()
            assertThrows("byte $i", FlacException::class.java) { FlacDecoder(info).decode(bad, 0, bad.size) }
        }
        val decoder = FlacDecoder(info)
        assertThrows(FlacException::class.java) { decoder.decode(good, 0, good.size - 1) }
        // Another rate, sample size or channel count than STREAMINFO says
        for (frame in listOf(constant(rateCode = 5), constant(sizeCode = 4), constant(channelCode = 1))) {
            assertThrows(FlacException::class.java) { decoder.decode(frame, 0, frame.size) }
            assertEquals(192, decoder.headerBlockSize)
        }
        // Reserved: sample size code 3, subframe types 2 and 13
        for (frame in listOf(constant(sizeCode = 3), constant(subframe = 2), constant(subframe = 13))) {
            assertThrows(FlacException::class.java) { decoder.decode(frame, 0, frame.size) }
        }
    }

    @Test
    fun `damaged frames are an error, never a crash`() {
        val random = Random(1)
        for (v in vectors) {
            val flac = file(v.name)
            val info = FlacStreamInfo.parse(flac.streamInfo)
            val decoder = FlacDecoder(info)
            val frames = ArrayList<ByteArray>()
            var at = flac.framesStart
            while (at < flac.data.size) {
                decoder.decode(flac.data, at, flac.data.size - at)
                frames += flac.data.copyOfRange(at, at + decoder.frameLength)
                at += decoder.frameLength
            }
            repeat(100) {
                val frame = frames[random.nextInt(frames.size)].copyOf()
                when (random.nextInt(3)) {
                    0 -> repeat(1 + random.nextInt(8)) { val bit = random.nextInt(frame.size * 8); frame[bit / 8] = (frame[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
                    1 -> frame[random.nextInt(frame.size)] = random.nextInt().toByte()
                }
                val length = if (random.nextBoolean()) frame.size else random.nextInt(frame.size + 1)
                try {
                    decoder.decode(frame, 0, length)
                } catch (_: FlacException) {
                }
            }
        }
        // Garbage behind a valid header: the frame CRC catches it, nothing reads past the frame
        val info = FlacStreamInfo.parse(streamInfo(16, 4096, 44100, 2, 16))
        repeat(300) {
            val junk = ByteArray(16 + random.nextInt(4000)).also(random::nextBytes)
            val header = frame(blockCode = 12, rateCode = 9, channelCode = random.nextInt(11), sizeCode = 4) {}.copyOf(6)
            val frame = header + junk
            try {
                FlacDecoder(info).decode(frame, 0, frame.size)
            } catch (_: FlacException) {
            }
        }
        assertThrows(FlacException::class.java) { FlacDecoder(info).decode(ByteArray(4), 2, 4) }
    }

    @Test(timeout = 20_000)
    fun `through Media3's decoder the output is the same`() {
        val v = vectors.first { it.name == "s24_stereo_96k" }
        val flac = file(v.name)
        val info = FlacStreamInfo.parse(flac.streamInfo)
        val decoder = FlacMediaDecoder(info, Format.NO_VALUE)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            for ((index, frame) in flac.frames(info).withIndex()) {
                val input = decoder.dequeueInputBuffer()!!
                input.ensureSpaceForWrite(frame.size + 7)
                // Not at the start of the buffer's array: the decoder must read from where the data is
                input.data!!.position(7)
                input.data!!.put(frame).flip().position(7)
                input.timeUs = index * 1000L
                decoder.queueInputBuffer(input)
                val output = decoder.next()
                val data = output.data!!
                digest.update(ByteArray(data.remaining()).also { data.get(it) })
                output.release()
            }
        } finally {
            decoder.release()
        }
        assertEquals(v.sha256, digest.digest().joinToString("") { "%02x".format(it) })
    }

    @Test(timeout = 20_000)
    fun `through Media3, a damaged frame plays as silence and a run of them is an error`() {
        val flac = file("s16_stereo_44k")
        val info = FlacStreamInfo.parse(flac.streamInfo)
        val decoder = FlacMediaDecoder(info, Format.NO_VALUE)
        val frames = flac.frames(info)
        val damaged = frames[1].copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        fun queue(bytes: ByteArray) {
            val input = decoder.dequeueInputBuffer()!!
            input.ensureSpaceForWrite(bytes.size)
            input.data!!.put(bytes).flip()
            decoder.queueInputBuffer(input)
        }
        try {
            queue(frames[0])
            decoder.next().release()
            // The header is fine: the silence is as long as it says
            queue(damaged)
            val silent = decoder.next()
            assertEquals(1024 * 2 * 2, silent.data!!.remaining())
            assertEquals(true, (0 until silent.data!!.remaining()).all { silent.data!!.get(it).toInt() == 0 })
            silent.release()
            queue(frames[2])
            decoder.next().release()
            assertThrows(FlacDecoderException::class.java) {
                repeat(20) {
                    queue(damaged)
                    decoder.next().release()
                }
            }
        } finally {
            decoder.release()
        }
    }

    private fun FlacMediaDecoder.next(): SimpleDecoderOutputBuffer {
        while (true) {
            dequeueOutputBuffer()?.let { return it }
            Thread.sleep(1)
        }
    }

    /** Decodes [frame] and reads the output back as signed samples of [bytes] bytes, interleaved. */
    private fun decodeOne(info: FlacStreamInfo, frame: ByteArray, bytes: Int): LongArray {
        val decoder = FlacDecoder(info)
        val n = decoder.decode(frame, 0, frame.size)
        assertEquals(frame.size, decoder.frameLength)
        val out = ByteBuffer.allocate(decoder.outputSize(n))
        decoder.write(out, n)
        val pcm = out.array()
        return LongArray(pcm.size / bytes) { i ->
            var v = 0L
            for (b in bytes - 1 downTo 0) v = (v shl 8) or (pcm[i * bytes + b].toLong() and 0xff)
            (v shl (64 - bytes * 8)) shr (64 - bytes * 8)
        }
    }

    /** A raw FLAC file: its STREAMINFO with the marker and block header, as Media3's extractor hands it on, and where the frames start. */
    private class FlacFile(val data: ByteArray) {
        val streamInfo = data.copyOfRange(0, 42)
        val framesStart: Int

        init {
            var at = 4
            while (true) {
                val last = data[at].toInt() and 0x80 != 0
                at += 4 + (((data[at + 1].toInt() and 0xff) shl 16) or ((data[at + 2].toInt() and 0xff) shl 8) or (data[at + 3].toInt() and 0xff))
                if (last) break
            }
            framesStart = at
        }

        /** The frames one by one, cut where the decoder says each ends. */
        fun frames(info: FlacStreamInfo): List<ByteArray> {
            val decoder = FlacDecoder(info)
            val frames = ArrayList<ByteArray>()
            var at = framesStart
            while (at < data.size) {
                decoder.decode(data, at, data.size - at)
                frames += data.copyOfRange(at, at + decoder.frameLength)
                at += decoder.frameLength
            }
            return frames
        }
    }

    /** STREAMINFO with the marker and its block header; frame sizes and the MD5 left unknown. */
    private fun streamInfo(minBlock: Int, maxBlock: Int, rate: Int, channels: Int, bits: Int): ByteArray {
        val w = BitWriter()
        for (c in "fLaC") w.bits(c.code.toLong(), 8)
        w.bits(0x80, 8); w.bits(34, 24)
        w.bits(minBlock.toLong(), 16); w.bits(maxBlock.toLong(), 16); w.bits(0, 24); w.bits(0, 24)
        w.bits(rate.toLong(), 20); w.bits(channels - 1L, 3); w.bits(bits - 1L, 5); w.bits(0, 36)
        repeat(16) { w.bits(0, 8) }
        return w.bytes()
    }

    /** A frame: header (with [header]'s explicit block size or rate), its CRC-8, the subframes [body] writes, padding and CRC-16. */
    private fun frame(
        variable: Boolean = false,
        blockCode: Int,
        rateCode: Int,
        channelCode: Int,
        sizeCode: Int,
        number: ByteArray = byteArrayOf(0),
        header: (BitWriter) -> Unit = {},
        body: (BitWriter) -> Unit,
    ): ByteArray {
        val w = BitWriter()
        w.bits(0x3ffe, 14); w.bits(0, 1); w.bits(if (variable) 1 else 0, 1)
        w.bits(blockCode.toLong(), 4); w.bits(rateCode.toLong(), 4); w.bits(channelCode.toLong(), 4); w.bits(sizeCode.toLong(), 3); w.bits(0, 1)
        for (b in number) w.bits(b.toLong() and 0xff, 8)
        header(w)
        w.bits(crc(w.bytes(), 8, 0x07).toLong(), 8)
        body(w)
        w.align()
        w.bits(crc(w.bytes(), 16, 0x8005).toLong(), 16)
        return w.bytes()
    }

    /** A CRC bit by bit, independent of the decoder's tables. */
    private fun crc(data: ByteArray, width: Int, polynomial: Int): Int {
        val top = 1 shl (width - 1)
        val mask = (1 shl width) - 1
        var crc = 0
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 0xff) shl (width - 8))
            repeat(8) { crc = if (crc and top != 0) ((crc shl 1) xor polynomial) and mask else (crc shl 1) and mask }
        }
        return crc
    }

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var byte = 0
        private var count = 0

        fun bits(value: Long, n: Int) {
            for (i in n - 1 downTo 0) {
                byte = (byte shl 1) or ((value ushr i) and 1).toInt()
                if (++count == 8) {
                    out.write(byte)
                    byte = 0
                    count = 0
                }
            }
        }

        /** A Rice code: the folded value's quotient in unary (zeros, then a one), then [k] low bits. */
        fun rice(value: Long, k: Int) {
            val u = if (value >= 0) value shl 1 else (-value shl 1) - 1
            bits(0, (u ushr k).toInt())
            bits(1, 1)
            bits(u and ((1L shl k) - 1), k)
        }

        fun align() {
            while (count != 0) bits(0, 1)
        }

        /** The whole bytes written so far. */
        fun bytes(): ByteArray = out.toByteArray()
    }
}
