package org.example.rakshaai

import java.util.Locale

/**
 * Concrete, explainable evidence found in the message text. This complements the
 * trained classifier and does not replace it. The patterns are English, plus
 * requests for secrets in Hinglish and Devanagari (see [HindiRequestPatterns]).
 */
enum class SignalType(val strong: Boolean, val description: String) {
    SECRET_REQUEST(true, "Asks you to share or enter a secret (OTP, PIN, password or card details)"),
    REMOTE_ACCESS(true, "Asks you to install or open a remote-access / screen-sharing app"),
    THREAT(false, "Warns that an account, service or delivery is blocked or will be"),
    REWARD_LURE(false, "Promises a prize, reward or unexpected money"),
    PAYMENT_REQUEST(false, "Asks you to pay or transfer money"),
    URGENCY(false, "Pressures you to act quickly"),
    PHONE_CALLBACK(false, "Asks you to contact a phone number given in the message")
}

data class Signal(val type: SignalType, val matchedText: String)

data class MessageSignals(
    val signals: List<Signal>,
    val mentionsSecret: Boolean
) {
    fun has(type: SignalType): Boolean = signals.any { it.type == type }
}

class MessageSignalDetector(private val urlDetector: URLDetector = URLDetector()) {

    fun detect(message: String): MessageSignals {
        val hasLink = urlDetector.analyze(message).isNotEmpty()
        val text = normalise(urlDetector.maskUrls(message))
        val clauses = text.split(CLAUSE_BREAK).filter { it.isNotBlank() }
        val mentionsSecret = SECRET.containsMatchIn(text) ||
            HindiRequestPatterns.mentionsSecret(text)
        // "Prize" or "winner" alone is ordinary school or club wording. It counts
        // only when the message also gives a link, number, payment or amount.
        val lure = REWARD.find(text) ?: PRIZE_WORD.find(text)?.takeIf {
            hasLink || PHONE.containsMatchIn(text) || MONEY_IN.containsMatchIn(text) ||
                PAYMENT.containsMatchIn(text) || AMOUNT.containsMatchIn(text)
        }
        val selfRequested = !hasLink && !hasUnverifiedNumber(text)

        val found = LinkedHashMap<SignalType, Signal>()
        fun add(type: SignalType, match: String) {
            if (type !in found) found[type] = Signal(type, match.trim())
        }

        // Entering a PIN or password is normal inside your own app. It becomes
        // evidence when the message also supplies a link, number or incentive.
        val baited = hasLink || lure != null ||
            PHONE.containsMatchIn(text) || MONEY_IN.containsMatchIn(text)

        for (clause in clauses) {
            firstRequest(TRANSFER_SECRET, clause)?.let { add(SignalType.SECRET_REQUEST, it) }
            if (mentionsSecret) {
                firstRequest(TRANSFER_PRONOUN, clause)?.let {
                    // Record which secret "it" refers to, for the explanation.
                    add(SignalType.SECRET_REQUEST, "$it (${SECRET.find(text)?.value})")
                }
            }
            if (baited) {
                firstRequest(ENTER_SECRET, clause)?.let { add(SignalType.SECRET_REQUEST, it) }
            }
            HindiRequestPatterns.find(clause, baited) { WarningContext.excuses(it, clause) }
                ?.let { add(SignalType.SECRET_REQUEST, it) }
            firstRequest(REMOTE, clause)?.let { add(SignalType.REMOTE_ACCESS, it) }
            firstRequest(PAYMENT, clause, NOUN_CONTEXT)?.let { add(SignalType.PAYMENT_REQUEST, it) }
            firstThreat(clause, selfRequested)?.let { add(SignalType.THREAT, it) }
            URGENCY.find(clause)?.let { add(SignalType.URGENCY, it.value) }
            PHONE.find(clause)?.let { add(SignalType.PHONE_CALLBACK, it.value) }
        }
        lure?.let { add(SignalType.REWARD_LURE, it.value) }

        return MessageSignals(found.values.toList(), mentionsSecret)
    }

    /**
     * True if [text] tells the reader to hand over or type a secret. Used to
     * reject unsafe AI output, so it is stricter than [detect].
     */
    fun containsSecretInstruction(text: String): Boolean {
        val clauses = normalise(text).split(CLAUSE_BREAK)
        return clauses.any { clause ->
            HindiRequestPatterns.find(clause, true) { false } != null ||
                firstRequest(TRANSFER_SECRET, clause, DESCRIPTION) != null ||
                firstRequest(HANDLE_SECRET, clause, DESCRIPTION) != null ||
                (SECRET.containsMatchIn(clause) &&
                    firstRequest(ANY_VERB_PRONOUN, clause, DESCRIPTION) != null)
        }
    }

    /**
     * First match of [pattern] that is not negated, not the sender's own action
     * and not quoted as part of a fraud warning.
     */
    private fun firstRequest(pattern: Regex, clause: String, alsoSkip: Regex? = null): String? =
        pattern.findAll(clause).firstOrNull { match ->
            val before = clause.substring(0, match.range.first)
            !NEGATION.containsMatchIn(before) &&
                !SENDER_ACTION.containsMatchIn(before) &&
                !WarningContext.excuses(before, clause) &&
                alsoSkip?.containsMatchIn(before) != true
        }?.value

    /**
     * A block that the reader asked for is not a threat. This applies only to a
     * completed action ("has been blocked as per your request") in a message with
     * no link and no ordinary phone number. A future "will be blocked" still counts.
     */
    private fun firstThreat(clause: String, selfRequested: Boolean): String? {
        val requested = selfRequested && USER_REQUESTED.containsMatchIn(clause)
        return THREAT.asSequence()
            .flatMap { it.findAll(clause) }
            .map { it.value }
            .firstOrNull { !(requested && COMPLETED.containsMatchIn(it)) }
    }

    /** True if the message gives a mobile number or any non-toll-free number to contact. */
    private fun hasUnverifiedNumber(text: String): Boolean =
        MOBILE.containsMatchIn(text) || PHONE.findAll(text).any { match ->
            val digits = TRAILING_NUMBER.find(match.value)?.value.orEmpty().filter { it.isDigit() }
            !digits.startsWith("1800") && !digits.startsWith("1860")
        }

    private fun normalise(message: String): String =
        TextDeobfuscator.clean(
            message
                // Wrapped lines: "Share your <newline> OTP" is one sentence.
                .replace(WRAP_AFTER_OPEN_WORD, "$1 ")
                .replace(WRAP_BEFORE_LOWERCASE, " ")
        )
            .lowercase(Locale.ROOT)
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('ँ', 'ं')
            .replace(Regex("""\brs\."""), "rs ")
            .replace(Regex("""[\r\n]+"""), ". ")
            .replace(Regex("""\s+"""), " ")

    internal companion object {
        // A dot between two digits (9.30) does not end a clause.
        private val CLAUSE_BREAK = Regex("""[!?;।]+|(?<!\d)\.+|\.+(?!\d)""")

        /** A line that ends in one of these words cannot be a finished sentence. */
        private val WRAP_AFTER_OPEN_WORD = Regex(
            """\b(your|my|our|the|a|an|to|not|never|don't|dont|share|send|enter|apna|apni)""" +
                """[ \t]*[\r\n]+[ \t]*""",
            RegexOption.IGNORE_CASE
        )

        private val WRAP_BEFORE_LOWERCASE =
            Regex("""(?<![.!?;:।\s])[ \t]*[\r\n]+[ \t]*(?=\p{Ll})""")

        const val SECRET_TERMS =
            """(?:otps?|one[- ]time[- ](?:password|passcode|pin|code)|""" +
                """(?:verification|security|authentication|login) code|\d[- ]?digit (?:code|pin|number)|""" +
                """(?:upi[- ]?|atm[- ]?|card[- ]?|m[- ]?)?(?<!location )(?<!map )pin(?![- ]?code)|""" +
                """passwords?|passcode|cvv|card (?:number|details)|""" +
                """(?:net ?banking|bank(?:ing)?|login) (?:credentials|details))"""

        /** Up to six words between a verb and its object, never skipping over a negation. */
        private const val GAP = """(?:(?!(?:never|not|don't|dont|mat|nahi|nahin)\b)[\w'/-]+[\s,:]+){0,6}?"""

        private const val TRANSFER =
            """(?:share|send|tell|give|forward|disclose|provide|reveal|read out|""" +
                """reply with|respond with|text us|whatsapp)"""

        private const val ENTRY = """(?:enter|submit|confirm|verify|update|type|input|fill)"""

        private val SECRET = Regex("""\b$SECRET_TERMS\b""")
        private val TRANSFER_SECRET = Regex("""\b$TRANSFER\b(?! you\b)\s+$GAP$SECRET_TERMS\b""")
        private val TRANSFER_PRONOUN = Regex(
            """\b$TRANSFER\s+(?:it|this code|the code|the same|the number)\b"""
        )
        private val ANY_VERB_PRONOUN = Regex(
            """\b(?:$TRANSFER|$ENTRY|read|reply)\s+(?:it|this|them|that)\b"""
        )
        private val ENTER_SECRET = Regex(
            """\b$ENTRY\b\s+$GAP(?:(?:upi|atm|card|m)[- ]?pin|pin(?![- ]?code)|passwords?|""" +
                """passcode|cvv|card (?:number|details)|""" +
                """(?:net ?banking|bank(?:ing)?|login) (?:credentials|details))\b"""
        )

        /** Any entering, checking or reading out of a secret, including an OTP. */
        private val HANDLE_SECRET = Regex("""\b(?:$ENTRY|read)\b\s+$GAP$SECRET_TERMS\b""")

        /** Only filler words may sit between the negation and the verb it negates. */
        private val NEGATION = Regex(
            """\b(?:never|not|don't|dont|avoid|cannot|can't|won't|shouldn't|mustn't|""" +
                """under no circumstances?)\b""" +
                """(?:[\s,/]+(?:to|ever|please|kindly|you|your|us|anyone|ask|asks|asked|asking|""" +
                """call|calls|request|requests|for|or|and|nor|disclose|disclosing|share|sharing|""" +
                """send|tell|give|forward|reveal|provide|enter|need|needs|have|required|""" +
                """under any circumstances)){0,12}[\s,/]*$"""
        )

        /** "We will send ..." describes the sender, not a request to the reader. */
        private val SENDER_ACTION = Regex("""\b(?:we|i)(?: will| shall|'ll)?(?: also)? $|\bwill (?:also )?$""")

        private val REMOTE = Regex(
            """\b(?:install|download|open|run)\b[^.]{0,60}?\b(?:any ?desk|team ?viewer|""" +
                """quick ?support|rust ?desk|air ?droid|screen[- ]?shar(?:e|ing)|""" +
                """remote[- ](?:access|support|desktop|control))\b"""
        )

        private val THREAT = listOf(
            Regex(
                """\b(?:account|a/c|card|sim|number|service|connection|power|electricity|""" +
                    """kyc|wallet|upi|net ?banking)\b.{0,60}?\b(?:will be|would be|shall be|""" +
                    """has been|have been|is being|is|gets?|going to be)\s+(?:temporarily |permanently )?""" +
                    """(?:blocked|locked|disabled|suspended|disconnected|deactivated|frozen|closed|""" +
                    """terminated|restricted|cut|expired)\b"""
            ),
            Regex("""\bkyc\b.{0,40}?\b(?:expired|expires|expiring|expiry|pending|incomplete)\b"""),
            Regex(
                """\b(?:parcel|package|shipment|courier|delivery)\b.{0,40}?""" +
                    """\b(?:on hold|is held|held at|failed|could not be delivered)\b"""
            ),
            Regex("""\b(?:legal action|arrest warrant)\b""")
        )

        private val REWARD = Regex(
            """\b(?:you(?:'ve| have)? won|lottery|jackpot|lucky draw)\b|""" +
                """\bwon (?:rs\b|inr\b|cash\b|₹|\$|£)|""" +
                """\b(?:u|ur) (?:have )?won\b|\bclaim (?:[\w₹£$,-]+ ){0,3}?prize\b|""" +
                """\byour (?:(?:free|cash|guaranteed|exclusive|special|lucky|bonus|rs|inr|""" +
                """[₹£\$]?\d[\d,]*) ){0,3}prize\b|""" +
                """\bprize (?:of |worth )(?:rs\b|inr\b|₹|\$|£)|""" +
                """\bcongratulations\b.{0,60}?\b(?:winner|prize)\b|""" +
                """\byou (?:are|have been) (?:a |the |our )?(?:lucky )?(?:winner|selected)\b""" +
                """.{0,40}?\b(?:winner|prize)\b|""" +
                """\byou are (?:a |the |our )(?:lucky )?winner\b|""" +
                """\bclaim\b.{0,40}?\b(?:reward|prize|cashback|refund|gift|money|bonus)\b|""" +
                """\b(?:reward|prize|cashback|refund|gift)\b.{0,30}?\bclaim\b"""
        )

        private val PAYMENT = Regex(
            """\b(?:pay(?! balance)|transfer|deposit|send)\b.{0,40}?""" +
                """(?:\b(?:rs|inr|fee|fees|charge|charges|money|amount)\b|\brs(?=\d)|₹|\$|£)"""
        )

        /** Counted as a lure only with a link, number, payment or amount (see detect). */
        private val PRIZE_WORD = Regex("""\b(?:prizes?|winners?)\b""")

        private val AMOUNT = Regex("""(?:\brs ?|\binr ?|₹ ?|£ ?|\$ ?)\d""")

        private val USER_REQUESTED = Regex(
            """\b(?:(?:as per|at|on) your request|as requested by you|""" +
                """as per (?:the )?request (?:received )?from you|as requested|""" +
                """as you (?:have )?requested)\b"""
        )

        private val COMPLETED = Regex("""\b(?:has been|have been|is|stands)\b""")

        /** An Indian mobile number, with or without +91 or a leading 0. */
        private val MOBILE =
            Regex("""(?<![\d-])(?:\+?91[ -]?|0)?[6-9]\d{4}[ -]?\d{5}(?!\d)""")

        private val TRAILING_NUMBER = Regex("""\+?\d[\d -]*$""")

        /** "your transfer of Rs 500" reports a transaction; it does not ask for one. */
        private val NOUN_CONTEXT = Regex("""\b(?:a|an|the|your|this|upi|bank|fund|neft|imps|rtgs|online) $""")

        /** "The message asks you to share ..." reports a request without making it. */
        private val DESCRIPTION = Regex(
            """(?:\b(?:message|sms|text|sender|it|scammers?|fraudsters?) (?:\w+ ){0,2}?""" +
                """(?:asks?|asking|requests?|requesting|wants?|urges?|urging|tells?|telling) """ +
                """(?:(?:you|people) )?to |""" +
                """\b(?:are|is|being) asked to |\b(?:a|any|the) requests? to )(?:\w+ or )?$"""
        )

        private val MONEY_IN = Regex(
            """\b(?:receive|get|claim|credit)\b.{0,30}?(?:\b(?:rs|inr|money|refund|cashback|amount)\b|₹)"""
        )

        private val URGENCY = Regex(
            """\b(?:urgent(?:ly)?|immediately|act now|right now|""" +
                """within \d+ ?(?:hours?|hrs?|minutes?|mins?)|last chance|""" +
                """final (?:notice|warning)|expires? (?:today|tonight)|""" +
                """before (?:midnight|tonight))\b"""
        )

        private val PHONE = Regex(
            """\b(?:call|contact|dial|whatsapp|phone|ring)\b.{0,40}?(?<!\d)\+?\d[\d -]{6,14}\d(?!\d)"""
        )
    }
}
