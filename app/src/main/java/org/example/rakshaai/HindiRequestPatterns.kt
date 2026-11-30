package org.example.rakshaai

/**
 * Requests to hand over or type a secret, written in romanised Hindi (Hinglish)
 * or Devanagari. This covers common imperative forms only; it is not Hindi
 * language understanding, and it does not detect Hindi threats or rewards.
 *
 * Input must already be lower-cased, with chandrabindu folded to anusvara.
 */
object HindiRequestPatterns {

    // ---- Hinglish -----------------------------------------------------------

    private const val HI_SEND =
        """(?:bhej(?:o|iye|ein|do)|bhej (?:do|de|dein|dijiye|dena)|""" +
            """bata(?:o|iye|ye(?! gaye)|yein|ein|do)|bata (?:do|de|dein|dijiye|dena)|""" +
            """de (?:do|dijiye|dein)|dedo|""" +
            """share (?:karo|kare|karen|karein|kijiye|kariye|kar do|kar de|kar dein|kardo))"""

    private const val HI_TYPE =
        """(?:da+l(?:o|iye|ein|en)|da+l (?:do|de|dein|dijiye)|""" +
            """enter (?:karo|kare|karen|karein|kijiye|kariye|kar do|kardo))"""

    private const val LATIN_ENTERED_SECRET =
        """(?:(?:upi[- ]?|atm[- ]?|card[- ]?|m[- ]?)?pin(?![- ]?code)|passwords?|""" +
            """passcode|cvv)"""

    private const val HI_NOT = """(?:mat|na|nahi|nahin|never|not)"""

    private const val HI_GAP = """(?:[\s,:-]+(?!$HI_NOT\b)[\w'/-]+){0,4}?[\s,:-]+"""

    private const val HI_FILLER =
        """(?:(?:apna|apni|apne|aapka|aapki|apka|mujhe|humein|hume|hamein|yeh|ye|""" +
            """ab|abhi|turant|jaldi|your)[\s,:-]+){0,3}"""

    // ---- Devanagari ---------------------------------------------------------

    private const val START = """(?<![\p{L}\p{M}])"""
    private const val END = """(?![\p{L}\p{M}])"""

    private const val DEV_OTP = """(?:ओटीपी|ओ\.?टी\.?पी\.?|otp)"""
    private const val DEV_ENTERED_SECRET =
        """(?:(?:(?:यूपीआई|upi|एटीएम|atm)[\s-]?)?(?:पिन(?![\s-]?कोड)|pin(?![\s-]?code))|""" +
            """पासवर्ड|password|सीवीवी|cvv)"""

    private const val DEV_SEND =
        """(?:भेजें|भेजे|भेजो|भेजिए|भेजिये|भेज (?:दें|दो|दीजिए|दीजिये)|""" +
            """बताएं|बताये|बतायें|बताओ|बताइए|बताइये|बता (?:दें|दो|दीजिए|दीजिये)|""" +
            """दे (?:दें|दो|दीजिए|दीजिये)|""" +
            """(?:शेयर|साझा) (?:करें|करे|करो|कीजिए|कीजिये|कर दें|कर दो))"""

    private const val DEV_TYPE =
        """(?:डालें|डाले|डालो|डालिए|डालिये|डाल (?:दें|दो)|दर्ज (?:करें|करे|करो|कीजिए))"""

    private const val DEV_NOT = """(?:न|ना|मत|नहीं)"""

    private const val DEV_GAP =
        """(?:[\s,:-]+(?!$DEV_NOT$END)[\p{L}\p{M}\p{N}'/-]+){0,4}?[\s,:-]+"""

    private const val DEV_FILLER =
        """(?:(?:अपना|अपनी|अपने|आपका|आपकी|मुझे|हमें|यह|ये|अभी|तुरंत|जल्दी)[\s,:-]+){0,3}"""

    private const val HINGLISH_SECRET = MessageSignalDetector.SECRET_TERMS

    /** A request pattern; [secretFirst] means the secret comes before the verb. */
    private class Request(val regex: Regex, val entry: Boolean, val secretFirst: Boolean)

    private fun hinglish(secret: String, verb: String, entry: Boolean) = listOf(
        Request(Regex("""\b$secret\b$HI_GAP$verb\b"""), entry, true),
        Request(Regex("""\b$verb\b[\s,:-]+$HI_FILLER$secret\b"""), entry, false)
    )

    private fun devanagari(secret: String, verb: String, entry: Boolean) = listOf(
        Request(Regex("""$START$secret$DEV_GAP$verb$END"""), entry, true),
        Request(Regex("""$START$verb[\s,:-]+$DEV_FILLER$secret$END"""), entry, false)
    )

    private val REQUESTS: List<Request> =
        hinglish(HINGLISH_SECRET, HI_SEND, false) +
            hinglish(LATIN_ENTERED_SECRET, HI_TYPE, true) +
            devanagari("(?:$DEV_OTP|$DEV_ENTERED_SECRET)", DEV_SEND, false) +
            devanagari(DEV_ENTERED_SECRET, DEV_TYPE, true)

    private val NEGATED_BEFORE = Regex("""(?:^|[\s,])(?:mat|na|nahi|nahin|न|ना|मत|नहीं)[\s,]*$""")

    /** "OTP batao mat" is negated; "bhejo nahi to ..." and "bhejo na" are not. */
    private val NEGATED_AFTER = Regex(
        """^[\s,]*(?:(?:mat\b|nahin?\b(?!\s*to\b))|(?:मत|नहीं(?!\s*तो))(?![\p{L}\p{M}]))"""
    )

    private val DEVANAGARI_SECRET =
        Regex("""$START(?:ओटीपी|ओ\.टी\.पी|पिन(?![\s-]?कोड)|पासवर्ड|सीवीवी)$END""")

    fun mentionsSecret(text: String): Boolean = DEVANAGARI_SECRET.containsMatchIn(text)

    /**
     * The first request in [clause], followed by the English name of the secret
     * so that the app can explain it. Typing a PIN or password counts only when
     * [allowEntry] is true (the message also has a link, number or incentive).
     */
    fun find(clause: String, allowEntry: Boolean, isExcused: (String) -> Boolean): String? {
        for (request in REQUESTS) {
            if (request.entry && !allowEntry) continue
            for (match in request.regex.findAll(clause)) {
                val before = clause.substring(0, match.range.first)
                if (NEGATED_BEFORE.containsMatchIn(before) || isExcused(before)) continue
                if (request.secretFirst &&
                    NEGATED_AFTER.containsMatchIn(clause.substring(match.range.last + 1))
                ) {
                    continue
                }
                return "${match.value} (${englishName(match.value)})"
            }
        }
        return null
    }

    private fun englishName(match: String): String = when {
        match.contains("otp") || match.contains("ओटीपी") || match.contains("ओ.टी") -> "otp"
        match.contains("upi") || match.contains("यूपीआई") -> "upi pin"
        match.contains("cvv") || match.contains("सीवीवी") -> "cvv"
        match.contains("pass") || match.contains("पासवर्ड") -> "password"
        match.contains("pin") || match.contains("पिन") -> "pin"
        else -> "code"
    }
}
