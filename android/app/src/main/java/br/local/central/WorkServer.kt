package br.local.central

import java.net.URI
import java.net.URLDecoder

/** A one-use T3 Code invitation. Never store the code or put it in saved state or diagnostics. */
internal class WorkInvite private constructor(val origin: String, val code: String) {
    companion object {
        private val AppLink = Regex("t3code(?:-[a-z]+)?")

        private fun originOf(uri: URI): String {
            val host = requireNotNull(uri.host).lowercase()
            val scheme = when (val name = requireNotNull(uri.scheme).lowercase()) {
                "wss" -> "https"
                else -> name
            }
            require(scheme == "https" || (scheme == "http" && host == "127.0.0.1"))
            require(uri.rawUserInfo == null && uri.port in -1..65535 && uri.port != 0)
            val port = if (uri.port == -1 || uri.port == (if (scheme == "https") 443 else 80)) "" else ":${uri.port}"
            return "$scheme://$host$port"
        }

        private fun parameters(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter(String::isNotEmpty)
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }

        /** A managed tunnel shows the code alone, so the server address is typed next to it. */
        fun parse(address: String, code: String): WorkInvite? = if (code.isBlank()) parse(address) else runCatching {
            val raw = address.trim()
            val uri = URI(if ("://" in raw) raw else "https://$raw")
            require(uri.rawPath.orEmpty() in setOf("", "/", "/pair") && uri.rawQuery == null && uri.rawFragment == null)
            WorkInvite(originOf(uri), checked(code.trim()))
        }.getOrNull()

        private fun checked(code: String) = code.also { require(Regex("[A-Za-z0-9._~-]{6,512}").matches(it)) }

        fun parse(input: String?): WorkInvite? = runCatching {
            val raw = requireNotNull(input).trim()
            require(raw.length in 1..4096)
            var uri = URI(raw)
            if (AppLink.matches(uri.scheme.orEmpty().lowercase())) {
                require(uri.rawAuthority == "pair" && uri.rawPath in setOf("", "/"))
                uri = URI(requireNotNull(parameters(uri.rawQuery)["pairingUrl"]).trim())
            }
            require(uri.rawPath == "/pair")
            val query = parameters(uri.rawQuery)
            val code = checked(requireNotNull(parameters(uri.rawFragment)["token"] ?: query["token"]))
            // The hosted page only carries the real server address. The code never goes to it.
            WorkInvite(originOf(query["host"]?.let { URI(it.trim()) } ?: uri), code)
        }.getOrNull()
    }
}
