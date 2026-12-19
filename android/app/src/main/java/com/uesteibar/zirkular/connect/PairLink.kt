package com.uesteibar.zirkular.connect

import java.net.URI
import java.net.URLDecoder

/**
 * What the web's "Connect a phone" QR code carries:
 * `zirkular://pair?server=<url-encoded base URL>&code=<pairing code>`.
 */
data class PairLink(val server: String, val code: String) {

    enum class Problem { NotAPairLink, MissingServer, BadServer, MissingCode }

    sealed interface Parsed {
        data class Ok(val link: PairLink) : Parsed
        data class Invalid(val problem: Problem) : Parsed
    }

    companion object {
        const val SCHEME = "zirkular"
        const val HOST = "pair"

        fun parse(text: String): Parsed {
            val uri = runCatching { URI(text.trim()) }.getOrNull()
            if (uri == null || !uri.scheme.equals(SCHEME, ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) {
                return Parsed.Invalid(Problem.NotAPairLink)
            }
            val params = query(uri.rawQuery)
            val rawServer = params["server"]?.trim().orEmpty()
            if (rawServer.isEmpty()) return Parsed.Invalid(Problem.MissingServer)
            val server = ServerUrl.parse(rawServer, assumeHttp = false) ?: return Parsed.Invalid(Problem.BadServer)
            val code = params["code"]?.trim().orEmpty()
            if (code.isEmpty()) return Parsed.Invalid(Problem.MissingCode)
            return Parsed.Ok(PairLink(server, code))
        }

        private fun query(raw: String?): Map<String, String> =
            raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate { pair ->
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                decode(key) to decode(value)
            }

        // The Charset overload of decode needs API 33; the charset-name one works from minSdk.
        private fun decode(s: String) = runCatching { URLDecoder.decode(s, Charsets.UTF_8.name()) }.getOrDefault(s)
    }
}

/** The base URL of a Zirkular server, as the app stores it: http or https, no trailing slash. */
object ServerUrl {
    /**
     * The base URL in [input], or null if it is not one. With [assumeHttp] (typed by hand),
     * a bare host such as `10.0.2.2:4000` means `http://10.0.2.2:4000`.
     */
    fun parse(input: String, assumeHttp: Boolean): String? {
        var text = input.trim()
        if (text.isEmpty()) return null
        if (assumeHttp && !text.contains("://")) text = "http://$text"
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
        return "$scheme://${uri.rawAuthority}${uri.rawPath.orEmpty().trimEnd('/')}"
    }

    /** How the app names a server to people: its host and port. */
    fun display(server: String): String = runCatching { URI(server).authority }.getOrNull() ?: server
}
