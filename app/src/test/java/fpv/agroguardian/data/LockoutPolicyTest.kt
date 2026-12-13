package fpv.agroguardian.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LockoutPolicyTest {
    private val now = 1_000_000L

    @Test
    fun `first failures do not lock`() {
        (1 until UserRepository.FREE_ATTEMPTS).forEach { assertEquals(0L, UserRepository.lockoutUntil(it, now)) }
    }

    @Test
    fun `lock doubles after each extra failure up to 15 minutes`() {
        assertEquals(now + 30_000, UserRepository.lockoutUntil(5, now))
        assertEquals(now + 60_000, UserRepository.lockoutUntil(6, now))
        assertEquals(now + 120_000, UserRepository.lockoutUntil(7, now))
        assertEquals(now + 15 * 60_000, UserRepository.lockoutUntil(50, now))
    }
}
