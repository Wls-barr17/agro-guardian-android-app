package fpv.agroguardian.security

/** Hex helpers that work on every API level and in plain JVM unit tests (unlike android.util.Base64). */
object Hex {
    private val DIGITS = "0123456789abcdef".toCharArray()

    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        bytes.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xFF
            out[index * 2] = DIGITS[value ushr 4]
            out[index * 2 + 1] = DIGITS[value and 0x0F]
        }
        return String(out)
    }

    /** Decodes a hex string, ignoring `:` and whitespace so certificate fingerprints can be pasted as shown. */
    fun decode(text: String): ByteArray {
        val clean = text.filterNot { it == ':' || it.isWhitespace() }.lowercase()
        require(clean.length % 2 == 0) { "Odd number of hex digits" }
        return ByteArray(clean.length / 2) { index ->
            val high = Character.digit(clean[index * 2], 16)
            val low = Character.digit(clean[index * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "Invalid hex digit" }
            ((high shl 4) or low).toByte()
        }
    }
}
