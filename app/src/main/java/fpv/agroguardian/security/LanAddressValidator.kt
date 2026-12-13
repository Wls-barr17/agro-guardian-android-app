package fpv.agroguardian.security

/**
 * Decides which analyzer addresses the app may connect to.
 *
 * The analyzer is a PC on the same local network as the phone, so only IP literals in private,
 * loopback, link-local or carrier-grade NAT ranges (the last one covers VPNs such as Tailscale) are
 * accepted. Host names are refused on purpose: resolving them would open the door to DNS spoofing
 * and DNS rebinding, and the token would never be sent to a public server by mistake.
 */
object LanAddressValidator {

    sealed interface Result {
        data class Valid(val host: String) : Result
        data class Invalid(val reason: String) : Result
    }

    fun validate(input: String): Result {
        val host = input.trim().removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return Result.Invalid("Escribe la IP del PC analizador")
        parseIpv4(host)?.let { octets ->
            return if (isPrivateIpv4(octets)) Result.Valid(host)
            else Result.Invalid("Solo se permiten IPs de red local (192.168.x.x, 10.x.x.x, 172.16-31.x.x)")
        }
        if (host.contains(':')) {
            return if (isPrivateIpv6(host)) Result.Valid(host)
            else Result.Invalid("Solo se permiten IPv6 locales (fe80::/10, fc00::/7, ::1)")
        }
        return Result.Invalid("Usa una dirección IP, no un nombre de dominio")
    }

    /** Parses strict dotted-quad notation; rejects octal/hex forms such as 010.1.1.1 or 0x7f.1. */
    internal fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toInt()
            if (value > 255) return null
            octets[index] = value
        }
        return octets
    }

    private fun isPrivateIpv4(o: IntArray): Boolean = when {
        o[0] == 10 -> true                                   // 10.0.0.0/8
        o[0] == 172 && o[1] in 16..31 -> true                // 172.16.0.0/12
        o[0] == 192 && o[1] == 168 -> true                   // 192.168.0.0/16
        o[0] == 127 -> true                                  // loopback
        o[0] == 169 && o[1] == 254 -> true                   // link-local
        o[0] == 100 && o[1] in 64..127 -> true               // CGNAT / Tailscale
        else -> false
    }

    private fun isPrivateIpv6(host: String): Boolean {
        val lower = host.lowercase().substringBefore('%')
        if (lower.any { !(it.isDigit() || it in 'a'..'f' || it == ':') }) return false
        if (lower == "::1") return true
        val firstGroup = lower.substringBefore(':').ifEmpty { return false }
        val value = firstGroup.toIntOrNull(16) ?: return false
        return (value and 0xFE00) == 0xFC00 ||   // fc00::/7 unique local
            (value and 0xFFC0) == 0xFE80          // fe80::/10 link-local
    }
}
