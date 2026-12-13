package fpv.agroguardian.analyzer

import okio.BufferedSource
import java.io.EOFException
import java.io.IOException

/**
 * Splits a `multipart/x-mixed-replace` MJPEG HTTP body into individual JPEG frames.
 *
 * Each part normally carries a `Content-Length` header (the analyzer bridge always sends one), and
 * the parser reads exactly that many bytes. Without it, the parser scans from the JPEG start marker
 * (FF D8) to the end marker (FF D9). Frames above [maxFrameBytes] are rejected, so a broken or
 * hostile server cannot make the app allocate unbounded memory.
 */
class MjpegParser(
    private val source: BufferedSource,
    private val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
) {

    /** Returns the next JPEG, or null at the end of the stream. */
    fun nextFrame(): ByteArray? {
        var contentLength = -1
        var sawHeaders = false
        // Skip blank lines and the boundary line, then read the part headers up to the empty line.
        while (true) {
            val line = readHeaderLine() ?: return null
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (sawHeaders) break else continue
            }
            if (trimmed.startsWith("--")) continue
            sawHeaders = true
            val colon = trimmed.indexOf(':')
            if (colon > 0 && trimmed.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                contentLength = trimmed.substring(colon + 1).trim().toIntOrNull()
                    ?: throw IOException("Invalid Content-Length")
            }
        }

        val frame = if (contentLength >= 0) {
            if (contentLength > maxFrameBytes) throw IOException("MJPEG frame too large: $contentLength bytes")
            source.readByteArray(contentLength.toLong())
        } else {
            readUntilEndOfImage()
        }
        if (frame.size < 4 || frame[0] != 0xFF.toByte() || frame[1] != 0xD8.toByte()) {
            throw IOException("Part is not a JPEG image")
        }
        return frame
    }

    /** Reads one header line; a line longer than [MAX_HEADER_LINE] is an error, never an unbounded buffer. */
    private fun readHeaderLine(): String? {
        if (source.exhausted()) return null
        return try {
            source.readUtf8LineStrict(MAX_HEADER_LINE.toLong())
        } catch (error: EOFException) {
            if (source.exhausted()) null else throw IOException("MJPEG header line too long")
        }
    }

    private fun readUntilEndOfImage(): ByteArray {
        val start = findMarker(SOI_SECOND, 0)
        if (start < 0) throw IOException("JPEG start marker not found")
        source.skip(start)
        val end = findMarker(EOI_SECOND, 2)
        if (end < 0) throw IOException("JPEG end marker not found within $maxFrameBytes bytes")
        return source.readByteArray(end + 2)
    }

    /** Finds `FF <second>` without buffering more than [maxFrameBytes] bytes. */
    private fun findMarker(second: Byte, fromIndex: Long): Long {
        var from = fromIndex
        while (true) {
            val index = source.indexOf(0xFF.toByte(), from, maxFrameBytes.toLong())
            if (index < 0) return -1
            if (!source.request(index + 2)) return -1
            if (source.buffer[index + 1] == second) return index
            from = index + 1
        }
    }

    companion object {
        const val DEFAULT_MAX_FRAME_BYTES = 4 * 1024 * 1024
        private const val MAX_HEADER_LINE = 1024
        private const val SOI_SECOND = 0xD8.toByte()
        private const val EOI_SECOND = 0xD9.toByte()
    }
}
