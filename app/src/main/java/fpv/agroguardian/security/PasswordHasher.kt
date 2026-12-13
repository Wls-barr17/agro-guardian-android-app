package fpv.agroguardian.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Password hashing with PBKDF2-HMAC-SHA256, a per-user random salt and a high iteration count.
 *
 * The iteration count is stored next to every hash, so it can be raised later: accounts are
 * re-hashed with the new cost on their next successful login (see [needsRehash]).
 * PBKDF2 is used because it ships with every Android version; no native code is needed.
 */
object PasswordHasher {
    /** OWASP 2023 recommendation for PBKDF2-HMAC-SHA256. */
    const val ITERATIONS = 210_000
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256

    private val random = SecureRandom()

    data class Hash(val hashHex: String, val saltHex: String, val iterations: Int)

    fun hash(password: CharArray, iterations: Int = ITERATIONS): Hash {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        return Hash(Hex.encode(derive(password, salt, iterations)), Hex.encode(salt), iterations)
    }

    /** Compares in constant time so the response time does not leak how many bytes matched. */
    fun verify(password: CharArray, stored: Hash): Boolean {
        val expected = Hex.decode(stored.hashHex)
        val actual = derive(password, Hex.decode(stored.saltHex), stored.iterations)
        return MessageDigest.isEqual(expected, actual)
    }

    fun needsRehash(stored: Hash): Boolean = stored.iterations < ITERATIONS

    /**
     * Runs a full hash and throws the result away. Used when a login names an account that does
     * not exist, so that case takes as long as a wrong password and accounts cannot be enumerated
     * by timing.
     */
    fun burnTime(password: CharArray) {
        derive(password, ByteArray(SALT_BYTES), ITERATIONS)
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

/** Local password policy. Returns a Spanish error message for the UI, or null when acceptable. */
object PasswordPolicy {
    const val MIN_LENGTH = 10
    private const val MAX_LENGTH = 128

    fun validate(password: CharArray, username: String = ""): String? {
        val text = String(password)
        return when {
            text.length < MIN_LENGTH -> "Usa al menos $MIN_LENGTH caracteres"
            text.length > MAX_LENGTH -> "Máximo $MAX_LENGTH caracteres"
            text.none { it.isLetter() } -> "Incluye al menos una letra"
            text.none { it.isDigit() } -> "Incluye al menos un número"
            username.isNotBlank() && text.contains(username, ignoreCase = true) ->
                "La contraseña no puede contener tu usuario"
            else -> null
        }
    }
}
