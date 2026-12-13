package fpv.agroguardian.security

import fpv.agroguardian.security.LanAddressValidator.Result
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressValidatorTest {

    private fun valid(host: String) = assertTrue("$host should be accepted", LanAddressValidator.validate(host) is Result.Valid)
    private fun invalid(host: String) = assertTrue("$host should be rejected", LanAddressValidator.validate(host) is Result.Invalid)

    @Test
    fun `private and local IPv4 ranges are accepted`() {
        listOf("192.168.1.50", "10.0.0.7", "172.16.0.1", "172.31.255.254", "127.0.0.1", "169.254.10.10", "100.101.102.103")
            .forEach(::valid)
    }

    @Test
    fun `public IPv4 addresses are rejected`() {
        listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.1.1", "100.128.0.1", "1.1.1.1").forEach(::invalid)
    }

    @Test
    fun `host names and tricky notations are rejected`() {
        listOf("", "analyzer.local", "evil.com", "192.168.1", "192.168.1.256", "0x7f.0.0.1", "010.0.0.1", "192.168.1.1.5", " ")
            .forEach(::invalid)
    }

    @Test
    fun `local IPv6 is accepted and global IPv6 is rejected`() {
        listOf("::1", "fe80::1", "fd12:3456::1", "[fd00::2]").forEach(::valid)
        listOf("2001:4860:4860::8888", "::ffff:8.8.8.8").forEach(::invalid)
    }
}
