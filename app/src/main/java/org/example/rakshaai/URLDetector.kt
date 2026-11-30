package org.example.rakshaai

import java.util.Locale

/**
 * Offline, purely textual URL inspection. Nothing is resolved, fetched or opened.
 */
class URLDetector {

    /** INFO notes are shown to the user but never raise the risk level. */
    enum class Severity { NONE, INFO, WEAK, STRONG }

    data class URLResult(
        val url: String,
        val riskLevel: String,
        val indicators: List<String>,
        val severity: Severity,
        /** The indicators that raise concern (everything except INFO notes). */
        val warnings: List<String>
    )

    fun analyze(message: String): List<URLResult> =
        findUrls(message).map { inspect(it) }.distinctBy { it.url }

    /** The message with every detected link replaced by a placeholder word. */
    fun maskUrls(message: String): String =
        URL_REGEX.replace(message) { match ->
            " link " + match.value.removePrefix(trimmed(match.value))
        }

    private fun findUrls(message: String): List<String> =
        URL_REGEX.findAll(message)
            .map { trimmed(it.value) }
            .filter { it.isNotEmpty() }
            .toList()

    private fun trimmed(url: String): String =
        url.trimEnd('.', ',', '!', '?', ')', ']', ';', ':')

    private fun inspect(url: String): URLResult {
        val findings = mutableListOf<Pair<Severity, String>>()
        fun flag(severity: Severity, text: String) = findings.add(severity to text)

        val hasScheme = url.contains("://")
        val rest = if (hasScheme) url.substringAfter("://") else url
        val authority = rest.takeWhile { it !in "/?#\\" }
        val path = rest.drop(authority.length).substringBefore('?').substringBefore('#')

        if (authority.contains('@')) {
            flag(Severity.STRONG, "URL contains an @ symbol, so the text before @ is not the real website")
        }

        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']') + "]"
        } else {
            hostPort.substringBefore(':')
        }.lowercase(Locale.ROOT).trimEnd('.')

        if (host.isEmpty()) {
            flag(Severity.WEAK, "Invalid or missing domain")
        } else {
            if (isNumericHost(host)) {
                flag(Severity.STRONG, "URL uses a numeric IP address instead of a domain name")
            }
            if (host in SHORTENERS) {
                flag(Severity.WEAK, "Shortened link hides the real destination")
            }
            if (host.split('.').any { it.startsWith("xn--") }) {
                flag(Severity.WEAK, "Internationalized domain encoding")
            } else if (host.any { it.code > 127 } && host.any { it in 'a'..'z' }) {
                flag(Severity.WEAK, "Domain mixes Latin and non-Latin characters")
            }
            if (host.length > 40) {
                flag(Severity.INFO, "Unusually long hostname")
            }
            if (host.count { it == '.' } >= 4 && !isNumericHost(host)) {
                flag(Severity.INFO, "Many subdomains detected")
            }
        }

        if (path.lowercase(Locale.ROOT).endsWith(".apk")) {
            flag(Severity.STRONG, "Link downloads an Android app file (.apk)")
        }
        if (rest.contains('\\')) {
            flag(Severity.WEAK, "URL contains a backslash")
        }
        if (url.startsWith("http://", ignoreCase = true)) {
            flag(Severity.INFO, "Connection is not encrypted (http)")
        }
        if (url.length > 120) {
            flag(Severity.INFO, "Unusually long URL")
        }

        val severity = findings.maxOfOrNull { it.first } ?: Severity.NONE
        val risk = when (severity) {
            Severity.STRONG -> "HIGHER CONCERN"
            Severity.WEAK -> "REVIEW LINK"
            Severity.INFO -> "MINOR NOTES ONLY"
            Severity.NONE -> "NO STRUCTURAL FLAGS"
        }

        return URLResult(
            url = url,
            riskLevel = risk,
            indicators = findings.map { it.second },
            severity = severity,
            warnings = findings.filter { it.first >= Severity.WEAK }.map { it.second }
        )
    }

    /** Dotted IPv4, bracketed IPv6, or an address written as one integer / hex value. */
    private fun isNumericHost(host: String): Boolean {
        if (host.startsWith("[")) return true
        if (HEX_OR_INTEGER_HOST.matches(host)) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part ->
            part.length in 1..3 && part.all { it in '0'..'9' } && part.toInt() <= 255
        }
    }

    private companion object {
        // 1) any http(s) link  2) www.  3) bare domain or IP followed by a path
        // 4) bare domain with a common ending. Email addresses are skipped.
        // Repetitions are bounded: unbounded groups can overflow the regex stack.
        val URL_REGEX = Regex(
            """https?://[^\s<>"']+""" +
                """|(?<![\w@./-])(?:""" +
                """www\.[^\s<>"']+""" +
                """|(?:(?:[a-z0-9-]{1,63}\.){1,10}[a-z]{2,24}|(?:\d{1,3}\.){3}\d{1,3})(?::\d{1,5})?/[^\s<>"']*""" +
                """|(?:[a-z0-9-]{1,63}\.){1,10}(?:com|net|org|co\.in|xyz|top|info|online|site|club|click|shop)(?![\w@-]|\.\w)""" +
                """)""",
            RegexOption.IGNORE_CASE
        )

        val HEX_OR_INTEGER_HOST = Regex("""0x[0-9a-f]+|\d{8,10}""")

        val SHORTENERS = setOf(
            "bit.ly", "tinyurl.com", "t.co", "goo.gl", "is.gd", "cutt.ly",
            "rb.gy", "ow.ly", "tiny.cc", "shorturl.at", "t.ly", "rebrand.ly"
        )
    }
}
