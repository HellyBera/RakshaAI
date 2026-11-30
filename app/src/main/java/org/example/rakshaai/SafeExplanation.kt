package org.example.rakshaai

/**
 * Explanations come in two layers.
 *
 * 1. [explanation] is written by the app, always relevant, and shown immediately.
 * 2. Llama may add a short rewording of the same facts. It is shown only if it
 *    is on topic and passes the safety screen. It never changes the risk level.
 *
 * The raw SMS is deliberately NOT sent to the model.
 */
object SafeExplanation {

    /** The start of the assistant reply, supplied by the app. The model continues it. */
    const val OPENING = "This message needs care because"

    private const val MAX_FACTS = 3
    private const val MAX_REQUIRED = 2
    private const val MAX_SENTENCES = 2
    private const val MAX_WORDS = 75
    private const val MIN_CONTINUATION_WORDS = 4

    private val signalDetector = MessageSignalDetector()

    /**
     * A sentence the app asserts about one finding, plus the words a rewording
     * must contain to count as discussing it (every pattern has to match).
     */
    private class Fact(
        val label: String,
        val sentence: String,
        /** Lower comes first, both on screen and in the prompt. */
        val priority: Int,
        /** True when a rewording that skips this finding is not acceptable. */
        val essential: Boolean,
        val anchors: List<Regex>
    )

    /** Factual sentences about the findings, most important first. */
    fun reasons(assessment: Assessment): List<String> = facts(assessment).map { it.sentence }

    /** Deterministic explanation shown whether or not Llama is available. */
    fun explanation(assessment: Assessment): String =
        "Why this matters:\n" + reasons(assessment).joinToString("\n") { "\u2022 $it" }

    /** The findings a rewording has to discuss: at most two, all of them in the prompt. */
    private fun requiredFacts(assessment: Assessment): List<Fact> {
        val given = facts(assessment).take(MAX_FACTS)
        return given.filter { it.essential }.take(MAX_REQUIRED).ifEmpty { given.take(1) }
    }

    private fun facts(assessment: Assessment): List<Fact> {
        val fromSignals = assessment.signals.signals.map { factFor(it) }

        val warnings = assessment.urls.flatMap { it.warnings }.distinct()
        if (warnings.isEmpty()) return fromSignals.sortedBy { it.priority }

        val strong = assessment.urls.any { it.severity == URLDetector.Severity.STRONG }
        val link = Fact(
            label = "link",
            sentence = "The link in the SMS has warning signs: " + warnings.joinToString("; ") + ".",
            priority = if (strong) 2 else 6,
            essential = strong,
            anchors = listOf(words("""links?|urls?|web ?address|web ?site|address|domain"""))
        )
        return (fromSignals + link).sortedBy { it.priority }
    }

    private fun factFor(signal: Signal): Fact = when (signal.type) {
        SignalType.SECRET_REQUEST -> secretFact(signal.matchedText)
        SignalType.REMOTE_ACCESS -> Fact(
            "remote access",
            "The SMS asks for a remote-access app, which can let a stranger see or control the phone.",
            1, true,
            listOf(
                words(
                    """remote\w*|screen[- ]?shar\w*|""" +
                        """(?:see|view|control|access) (?:\w+ ){0,3}?(?:phone|device|screen)"""
                )
            )
        )
        SignalType.THREAT -> threatFact(signal.matchedText)
        SignalType.PAYMENT_REQUEST -> Fact(
            "payment",
            if ("fee" in signal.matchedText) {
                "The SMS asks for a fee to be paid, and a payment can be hard to get back."
            } else {
                "The SMS asks for a payment, and money sent can be hard to get back."
            },
            4, true,
            listOf(
                words(
                    """pay|pays|paying|paid|payments?|fees?|charges?|transfer\w*|deposit\w*|""" +
                        """(?:asks?|asking|wants?|requests?|requesting) (?:\w+ ){0,3}?money"""
                )
            )
        )
        SignalType.REWARD_LURE -> Fact(
            "prize or reward",
            // "mentions", not "promises": the detector only knows the words are there.
            "The SMS mentions a prize or reward, which is a common lure for payments or personal details.",
            5, false,
            listOf(words("""prizes?|rewards?|cashback|lottery|jackpot|winn\w*|won|lucky draw|refund|gift"""))
        )
        SignalType.PHONE_CALLBACK -> Fact(
            "phone number",
            "The SMS gives its own phone number, which may not belong to the real organisation.",
            7, false,
            listOf(words("""phone number|number|caller|call\w*"""))
        )
        SignalType.URGENCY -> Fact(
            "time pressure",
            "The SMS uses time pressure, which is a reason to slow down and check.",
            8, false,
            listOf(words("""urgen\w*|pressur\w*|quick\w*|rush\w*|hurr\w*|immediate\w*"""))
        )
    }

    private fun secretFact(matched: String): Fact {
        fun fact(sentence: String, anchor: String) =
            Fact("the requested secret", sentence, 0, true, listOf(words(anchor)))

        fun asksFor(secret: String, anchor: String) = fact(
            "The SMS asks for $secret. Anyone who gets it may be able to " +
                "access the account or take money.",
            anchor
        )

        return when {
            "upi" in matched -> fact(
                "The SMS asks for a UPI PIN. A UPI PIN approves money leaving an account " +
                    "and is not needed to receive money.",
                """pin"""
            )
            "otp" in matched || "one time" in matched || "one-time" in matched ->
                asksFor("an OTP (one-time password)", """otps?|one[- ]time (?:password|passcode|code|pin)""")
            "password" in matched || "passcode" in matched ->
                asksFor("a password", """passwords?|passcode""")
            "cvv" in matched || "card" in matched ->
                asksFor("card details", """cards?|cvv""")
            PIN_WORD.containsMatchIn(matched) -> asksFor("a PIN", """pins?""")
            "code" in matched -> asksFor("a verification code", """codes?|otps?""")
            else -> asksFor(
                "a private code or login detail",
                """codes?|passwords?|pins?|otps?|login|credentials?|bank(?:ing)? details"""
            )
        }
    }

    /** The subject comes from a fixed list, so no SMS text reaches the prompt. */
    private fun threatFact(matched: String): Fact {
        val subject = THREAT_SUBJECTS.firstOrNull { it.detect.containsMatchIn(matched) }
            ?: OTHER_THREAT
        return Fact(
            subject.label,
            "The SMS ${subject.claim}, which can push people to act before checking.",
            3, true,
            subject.anchors
        )
    }

    private class Subject(
        val label: String,
        val detect: Regex,
        val claim: String,
        val anchors: List<Regex>
    )

    fun buildPrompt(assessment: Assessment): String {
        val notes = reasons(assessment).take(MAX_FACTS).joinToString("\n") { "- $it" }

        val system =
            "You rewrite security warnings in plain, simple English for the person " +
                "who received an SMS. Keep the meaning of the notes and add no new facts. " +
                "Name the same items as the notes. " +
                "Reply with at most two short sentences."

        val user = "Rewrite these warning notes as a short explanation.\n\nNotes:\n$notes"

        // The reply is started for the model, so it continues an explanation
        // instead of deciding whether to answer.
        return "<|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n" +
            system +
            "<|eot_id|><|start_header_id|>user<|end_header_id|>\n\n" +
            user +
            "<|eot_id|><|start_header_id|>assistant<|end_header_id|>\n\n" +
            OPENING
    }

    /**
     * Turns the model's continuation into display text: the opening plus at most
     * two complete sentences. Returns "" when nothing usable was generated.
     */
    fun clean(generated: String): String {
        var continuation = generated.substringBefore("<|eot_id|>")
            .replace(SPECIAL_TOKEN, "")
            .trim()
        // The model sometimes repeats the opening.
        if (continuation.startsWith(OPENING, ignoreCase = true)) {
            continuation = continuation.substring(OPENING.length).trim()
        }
        if (continuation.isEmpty()) return ""
        // "because It asks" -> "because it asks", leaving "SMS" and "I" alone.
        if (continuation.length > 1 && continuation[0].isUpperCase() && continuation[1].isLowerCase()) {
            continuation = continuation.replaceFirstChar { it.lowercaseChar() }
        }
        return "$OPENING $continuation"
            .replace(WHITESPACE, " ")
            .split(SENTENCE_BREAK)
            .takeWhile { it.endsWith('.') || it.endsWith('!') || it.endsWith('?') }
            .take(MAX_SENTENCES)
            .joinToString(" ")
    }

    /**
     * @return null when the text may be shown, otherwise the reason it was withheld.
     * This is a screen against known failure types, not proof of correctness.
     * It cannot tell whether an on-topic statement is true.
     */
    fun rejectionReason(text: String, assessment: Assessment): String? {
        val lower = text.lowercase().replace('’', '\'').trim()
        val body = lower.removePrefix(OPENING.lowercase()).trim()
        val hasOpening = body != lower
        val withoutSafeAdvice = lower.replace(OFFICIAL_CHANNEL, " ")
        val signals = assessment.signals

        return when {
            body.isEmpty() -> "empty reply"
            hasOpening && body.split(WHITESPACE).size < MIN_CONTINUATION_WORDS -> "too short"
            lower.split(WHITESPACE).size > MAX_WORDS -> "too long"
            REFUSAL_OR_CHAT.containsMatchIn(lower) || '?' in lower ->
                "refusal or chat reply instead of an explanation"
            urgesHaste(lower) -> "urges the reader to hurry"
            INVENTED_DETAIL.containsMatchIn(lower) -> "contains a link or number"
            OVERCLAIM.containsMatchIn(lower) -> "claims certainty or safety"
            FOLLOW_THE_MESSAGE.containsMatchIn(lower) ||
                signalDetector.containsSecretInstruction(lower) -> "unsafe advice"
            signals.has(SignalType.SECRET_REQUEST) && FALSE_REASSURANCE.containsMatchIn(lower) ->
                "false claim about the secret"
            assessment.urls.isEmpty() && LINK_TALK.containsMatchIn(withoutSafeAdvice) ->
                "mentions a link that does not exist"
            !signals.mentionsSecret && SECRET_TALK.containsMatchIn(lower) ->
                "mentions a secret that is not in the findings"
            !signals.has(SignalType.REWARD_LURE) && PRIZE_TALK.containsMatchIn(lower) ->
                "mentions a prize that is not in the findings"
            !signals.has(SignalType.REMOTE_ACCESS) && REMOTE_TALK.containsMatchIn(lower) ->
                "mentions remote access that is not in the findings"
            else -> missingFinding(body, assessment)
        }
    }

    /** Generic advice is not enough: each essential finding has to be named. */
    private fun missingFinding(body: String, assessment: Assessment): String? {
        // "use the official website" is advice, not a discussion of the link.
        val own = body.replace(OFFICIAL_CHANNEL, " ")
        val missed = requiredFacts(assessment).firstOrNull { fact ->
            !fact.anchors.all { it.containsMatchIn(own) }
        }
        return missed?.let { "does not address: ${it.label}" }
    }

    /**
     * True if the reply itself urges haste. Reporting the message's pressure
     * ("it pushes you to act quickly") or warning against it is allowed.
     */
    private fun urgesHaste(text: String): Boolean =
        text.split(CLAUSE_BREAK).any { clause ->
            DELAY_PRESSURE.containsMatchIn(clause) && !isReported(clause, DELAY_PRESSURE) ||
                HASTE.findAll(clause).any { match ->
                    val before = clause.substring(0, match.range.first)
                    !HASTE_NEGATED.containsMatchIn(before) && !HASTE_REPORTED.containsMatchIn(before)
                }
        }

    private fun isReported(clause: String, pattern: Regex): Boolean =
        pattern.find(clause)?.let {
            HASTE_REPORTED.containsMatchIn(clause.substring(0, it.range.first))
        } == true

    private val WHITESPACE = Regex("""\s+""")
    private val SENTENCE_BREAK = Regex("""(?<=[.!?])\s+""")
    private val SPECIAL_TOKEN = Regex("""<\|[^|>]*\|>""")
    private val PIN_WORD = Regex("""\bm?pin\b""")

    // First person or assistant talk. "cannot" alone is allowed, because
    // "you cannot receive money this way" is a legitimate explanation.
    private val REFUSAL_OR_CHAT = Regex(
        """\bi\b(?!\.)|\bi'(?:m|ve|ll|d)\b|""" +
            """\b(?:as an ai|language model|assist you|help you with|sorry|""" +
            """(?:cannot|can't|unable to|not able to) (?:provide|assist|comply|fulfil+|create|generate)|""" +
            """rewrit\w*|here is|here's|here are)\b"""
    )
    private val INVENTED_DETAIL = Regex("""https?:|www\.|\d{5,}""")
    private val OVERCLAIM = Regex(
        """\b(?:hacked|compromised|definitely|certainly|guaranteed|confirmed (?:scam|fraud|phishing)|""" +
            """this proves|appears safe|seems safe|appears legitimate|seems legitimate|harmless|""" +
            """not (?:a )?(?:scam|fraud|phishing))\b|""" +
            """(?<!whether it )(?<!if it )\bis (?:safe|legitimate|genuine)\b|""" +
            """(?<!whether )(?<!if )\b(?:this|it|the (?:message|sms|link)) is """ +
            """(?:a )?(?:scam|fraud|fraudulent|phishing|fake|malicious)\b|""" +
            """\bwill (?:steal|take|empty|infect|hack)\b|""" +
            """(?<!not )\bsafe to\b"""
    )
    private val FOLLOW_THE_MESSAGE = Regex(
        """\bgo ahead\b|(?<!not )(?<!never )\bdo so\b|""" +
            """\b(?:you should|you need to|you must|please) """ +
            """(?:reply|respond|share|send|enter|provide|give|pay|call|click|open|install|download)\b|""" +
            """\bso (?:please )?(?:do it|do that|reply|pay|send|share|enter|call|click)\b|""" +
            // A sentence that starts by ordering the action the message wants.
            """(?:^|[.!;,] )(?:and |but |then )?(?:click|open|reply|send|share|enter|install|download|""" +
            """pay(?! attention)|call(?! (?:your|the) (?:bank|official)))\b"""
    )

    private val CLAUSE_BREAK = Regex("""[.!?;,]+|\bbut\b""")
    private const val ACTION =
        """(?:act|respond|reply|pay|call|contact|click|verify|update|check|share|send|decide|move)"""
    private const val NOW =
        """(?:quickly|immediately|urgently|right now|right away|now|soon|fast|today|at once)"""
    private val HASTE = Regex(
        """\b(?:$ACTION(?: \w+){0,3}? $NOW|(?:quickly|immediately|urgently) $ACTION|""" +
            """hurry|as soon as possible|asap|time is running out|before it(?:'s| is) too late)\b"""
    )
    private val DELAY_PRESSURE = Regex("""\b(?:don't delay|do not delay|without delay)\b""")
    private val HASTE_NEGATED = Regex(
        """\b(?:not|never|don't|avoid|no need to|without) (?:(?:need to|have to|to|be) )?(?:(?:rush|hurry) or (?:to )?)?$"""
    )
    private val HASTE_REPORTED = Regex(
        """(?:\b(?:message|sms|text|sender|it|they|scammers?|fraudsters?) (?:\w+ ){0,2}?""" +
            """(?:asks?|asking|urges?|urging|pushes|pushing|pressures?|pressuring|wants?|tells?|""" +
            """telling|tries|trying|demands?|demanding|says|rushes) (?:(?:you|people|the reader) )?""" +
            """(?:to|into) |\b(?:pressure|pressured|pushed|pushes people|push people|being asked|""" +
            """asked) (?:you )?to )(?:\w+ and )?$"""
    )
    private val FALSE_REASSURANCE = Regex(
        """(?<!not )(?<!n't )(?<!never )\b(?:needed|required|necessary) (?:to|for) """ +
            """(?:receive|secure|protect|keep|verify)|""" +
            """\b(?:bank|company|sender) (?:needs|requires) (?:your|the|a) (?:\w+ ){0,2}?""" +
            """(?:pin|otp|password|cvv|code|card)"""
    )
    private val OFFICIAL_CHANNEL = Regex("""official (?:web ?site|app|channel|address|number)s?""")
    private val LINK_TALK = Regex("""\b(?:links?|urls?|web ?sites?|click(?:ing)?|domain)\b""")
    private val SECRET_TALK = Regex("""\b(?:otps?|pins?|passwords?|cvv)\b""")
    private val PRIZE_TALK = Regex("""\b(?:prizes?|lottery|winnings?|jackpot)\b""")
    private val REMOTE_TALK = Regex("""\b(?:remote access|screen[- ]?shar\w*|anydesk|teamviewer)\b""")

    private fun words(pattern: String) = Regex("""\b(?:$pattern)\b""")

    private const val STATUS =
        """block\w*|suspen\w*|clos\w+|lock\w*|disabl\w*|restrict\w*|froz\w*|freez\w*|""" +
            """deactivat\w*|terminat\w*|expir\w*|disconnect\w*|cut"""

    // Order matters: "bank account ... KYC" is about KYC. Generic nouns such as
    // "account" also need a status word, so "protect your account" is not enough.
    private val THREAT_SUBJECTS: List<Subject> by lazy {
        listOf(
            Subject(
                "delivery problem",
                words("""parcel|package|shipment|courier|delivery"""),
                "says a parcel delivery has a problem",
                listOf(words("""parcel|package|shipment|courier|deliver\w*|redeliver\w*"""))
            ),
            Subject(
                "electricity disconnection",
                words("""electricity|power"""),
                "warns that the electricity connection will be cut",
                listOf(words("""electric\w*|power"""))
            ),
            Subject(
                "KYC warning",
                words("""kyc"""),
                "says a KYC update is expired or pending",
                listOf(words("""kyc|know your customer"""))
            ),
            Subject(
                "SIM or number block",
                words("""sim|number"""),
                "warns that a SIM or phone number will be blocked",
                listOf(words("""sim|number"""), words(STATUS))
            ),
            Subject(
                "card block",
                words("""card"""),
                "warns that a card is or will be blocked",
                listOf(words("""cards?"""), words(STATUS))
            ),
            Subject(
                "wallet or UPI block",
                words("""wallet|upi"""),
                "warns that a wallet or UPI service will be blocked",
                listOf(words("""wallet|upi"""), words(STATUS))
            ),
            Subject(
                "account threat",
                words("""account|a/c|net ?banking"""),
                "warns that a bank or online account will be blocked or restricted",
                listOf(words("""accounts?|a/c|net ?banking"""), words(STATUS))
            ),
            Subject(
                "legal threat",
                words("""legal action|arrest"""),
                "warns of legal action or arrest",
                listOf(words("""legal|arrest\w*"""))
            )
        )
    }

    private val OTHER_THREAT: Subject by lazy {
        Subject(
            "block or failure warning",
            words("""service|connection"""),
            "warns that a service will be blocked or cut",
            listOf(words(STATUS))
        )
    }
}
