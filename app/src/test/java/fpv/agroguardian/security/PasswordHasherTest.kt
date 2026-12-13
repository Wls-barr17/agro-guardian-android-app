package fpv.agroguardian.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordHasherTest {

    @Test
    fun `correct password verifies and wrong one does not`() {
        val stored = PasswordHasher.hash("campo-seguro-2026".toCharArray(), iterations = 1_000)
        assertTrue(PasswordHasher.verify("campo-seguro-2026".toCharArray(), stored))
        assertFalse(PasswordHasher.verify("campo-seguro-2027".toCharArray(), stored))
    }

    @Test
    fun `same password gets a different salt and hash every time`() {
        val first = PasswordHasher.hash("misma-clave-123".toCharArray(), iterations = 1_000)
        val second = PasswordHasher.hash("misma-clave-123".toCharArray(), iterations = 1_000)
        assertNotEquals(first.saltHex, second.saltHex)
        assertNotEquals(first.hashHex, second.hashHex)
        assertEquals(64, first.hashHex.length) // 256-bit key
        assertEquals(32, first.saltHex.length) // 128-bit salt
    }

    @Test
    fun `hashes below the current cost are flagged for rehash`() {
        assertTrue(PasswordHasher.needsRehash(PasswordHasher.Hash("00", "00", 100_000)))
        assertFalse(PasswordHasher.needsRehash(PasswordHasher.Hash("00", "00", PasswordHasher.ITERATIONS)))
    }

    @Test
    fun `password policy`() {
        assertNotNull(PasswordPolicy.validate("corta1".toCharArray()))
        assertNotNull(PasswordPolicy.validate("sinnumerosaqui".toCharArray()))
        assertNotNull(PasswordPolicy.validate("1234567890123".toCharArray()))
        assertNotNull(PasswordPolicy.validate("operador2026x".toCharArray(), username = "operador"))
        assertNull(PasswordPolicy.validate("vacas-y-drones-42".toCharArray(), username = "wilson"))
    }

    @Test
    fun `hex round trip and fingerprint formats`() {
        val bytes = ByteArray(32) { it.toByte() }
        assertEquals(bytes.toList(), Hex.decode(Hex.encode(bytes)).toList())
        assertEquals(listOf(0xAB.toByte(), 0x01), Hex.decode("AB:01").toList())
        assertEquals(listOf(0xAB.toByte(), 0x01), Hex.decode("ab 01").toList())
    }
}
