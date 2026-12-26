package com.joetr.andy.mobile.data

/**
 * Redacts private hostnames, usernames, IP addresses, emails, and home paths from
 * diagnostic logs while preserving network classification (`local network`, `Tailscale`, etc.).
 */
class DiagnosticScrubber(
    private val knownNames: () -> List<Pair<String, String>> = { emptyList() },
) {
    private val addresses = LinkedHashMap<String, String>()

    @Synchronized
    fun scrub(text: String): String {
        var result = text
        val names = knownNames()
            .filter { it.first.trim().length >= 2 }
            .sortedByDescending { it.first.length }
        for ((value, label) in names) {
            val regex = Regex(
                "(?<![\\p{L}\\p{N}])${Regex.escape(value)}(?![\\p{L}\\p{N}])",
                RegexOption.IGNORE_CASE,
            )
            result = regex.replace(result, "[$label]")
        }
        result = EMAIL.replace(result, "[email]")
        result = HOME.replace(result) { "${it.groupValues[1]}[user]" }
        result = LOCAL_NAME.replace(result, "[host name]")
        result = IPV4.replace(result) { labelAddress(it.value) }
        return IPV6.replace(result) { labelAddress(it.value) }
    }

    private fun labelAddress(address: String): String {
        if (address == "127.0.0.1" || address == "::1" || address == "::") return address
        return addresses.getOrPut(address.lowercase()) {
            "[address ${addresses.size + 1}, ${classifyAddress(address)}]"
        }
    }

    companion object {
        private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
        private val HOME = Regex("(/(?:Users|home)/)(?!\\[)[^/\\s\"':,)]+")
        private val LOCAL_NAME = Regex(
            "(?<![\\w.-])[\\w-]+(?:\\.[\\w-]+)*\\.(?:local|lan|home|internal|ts\\.net)(?![\\w-]|\\.\\w)",
            RegexOption.IGNORE_CASE,
        )
        private val IPV4 = Regex("(?<!version )(?!0\\.)(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?!\\.?\\d)")
        private val IPV6 = Regex(
            "(?<![\\w:.])(?:(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?::(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?)(?:%\\w+)?(?![\\w:])",
            RegexOption.IGNORE_CASE,
        )

        fun classifyAddress(host: String): String {
            val parts = host.split('.').map { it.toIntOrNull() }
            if (parts.size == 4 && parts.all { it != null && it in 0..255 }) {
                val a = parts[0]!!
                val b = parts[1]!!
                return when {
                    a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) -> "local network"
                    a == 100 && b in 64..127 -> "Tailscale or CGNAT"
                    a == 169 && b == 254 -> "link-local"
                    else -> "internet"
                }
            }
            val lower = host.lowercase()
            return when {
                ':' in host -> when {
                    lower.startsWith("fd7a:115c:a1e0") -> "Tailscale IPv6"
                    lower.startsWith("fe80") -> "IPv6 link-local"
                    lower.startsWith("fd") || lower.startsWith("fc") -> "IPv6 private"
                    else -> "IPv6"
                }
                lower.endsWith(".local") -> "Bonjour name"
                lower.endsWith(".ts.net") -> "Tailscale name"
                '.' in host -> "host name"
                else -> "short host name"
            }
        }
    }
}
