package fpv.agroguardian.analyzer

import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class MjpegParserTest {

    private val jpegA = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    private val jpegB = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 0xFF.toByte(), 0x00, 8, 0xFF.toByte(), 0xD9.toByte())

    private fun part(jpeg: ByteArray, withLength: Boolean = true): Buffer = Buffer().apply {
        writeUtf8("--frame\r\n")
        writeUtf8("Content-Type: image/jpeg\r\n")
        if (withLength) writeUtf8("Content-Length: ${jpeg.size}\r\n")
        writeUtf8("\r\n")
        write(jpeg)
        writeUtf8("\r\n")
    }

    @Test
    fun `reads consecutive frames using Content-Length`() {
        val stream = Buffer().apply {
            writeAll(part(jpegA))
            writeAll(part(jpegB))
        }
        val parser = MjpegParser(stream)
        assertArrayEquals(jpegA, parser.nextFrame())
        assertArrayEquals(jpegB, parser.nextFrame())
        assertNull(parser.nextFrame())
    }

    @Test
    fun `falls back to JPEG markers without Content-Length`() {
        val stream = Buffer().apply {
            writeAll(part(jpegB, withLength = false))
            writeAll(part(jpegA, withLength = false))
        }
        val parser = MjpegParser(stream)
        assertArrayEquals(jpegB, parser.nextFrame())
        assertArrayEquals(jpegA, parser.nextFrame())
    }

    @Test(expected = IOException::class)
    fun `rejects frames above the size limit`() {
        val big = ByteArray(2048).also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
        }
        MjpegParser(part(big), maxFrameBytes = 1024).nextFrame()
    }

    @Test(expected = IOException::class)
    fun `rejects parts that are not JPEG`() {
        MjpegParser(part(byteArrayOf(1, 2, 3, 4, 5))).nextFrame()
    }

    @Test(expected = IOException::class)
    fun `rejects endless header lines`() {
        val stream = Buffer().apply { writeUtf8("X-Junk: " + "a".repeat(5000) + "\r\n\r\n") }
        MjpegParser(stream).nextFrame()
    }
}
