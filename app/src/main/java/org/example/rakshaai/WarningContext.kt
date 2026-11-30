package org.example.rakshaai

/**
 * Recognises the narrow wordings in which a risky request is quoted as a warning,
 * for example "Fraudsters may ask you to share your OTP".
 *
 * Each pattern must end immediately before the request verb. A warning elsewhere
 * in the message therefore never excuses a separate direct request.
 */
object WarningContext {

    private const val S = """[\s,]+"""

    private const val BAD_ACTOR =
        """(?:fraudsters?|scammers?|cheats?|criminals?|con ?men|hackers?|imposters?|""" +
            """impostors?|(?:fraud|fraudulent|fake|spam) """ +
            """(?:callers?|calls?|messages?|sms|agents?|officials?))"""

    private const val FILLER =
        """(?:may|might|can|could|will|would|often|sometimes|usually|also|even|call|calls|""" +
            """phone|text|message|contact|you|and|then|try|tries|to|pose|posing|pretend|""" +
            """pretending|as|be|from|your|the|a|bank|rbi|official|officials|staff|""" +
            """executives?|employees?|representatives?|agents?|customer care)"""

    private const val ASK =
        """(?:asks?|requests?|tricks?|urges?|pressures?|convinces?|forces?|tells?)(?:ing)?"""

    /** "... to share" or "... to click a link or share". */
    private const val TO =
        """$S(?:to|into)$S(?:(?:[\w'-]+$S){1,4}?or$S)?$"""

    private val PATTERNS = listOf(
        // Fraudsters may call and ask you to ...
        Regex(
            """\b$BAD_ACTOR(?:$S$FILLER){0,10}?$S$ASK""" +
                """(?:$S(?:you|people|customers|users))?$TO"""
        ),
        // Do not respond to calls asking you to ... / Beware of anyone asking you to ...
        Regex(
            """\b(?:do not|don't|dont|never|avoid|beware of|""" +
                """be (?:wary|careful|cautious|alert) (?:of|about|against))$S""" +
                """(?:(?:(?:respond|reply)(?:ing)? to|answer(?:ing)?|trust(?:ing)?|""" +
                """entertain(?:ing)?|believ(?:e|ing)|fall(?:ing)? for)$S)?""" +
                """(?:(?:any|such|the|fake|fraud|unknown|suspicious|phone)$S){0,3}""" +
                """(?:calls?|messages?|sms|e-?mails?|callers?|links?|any ?one|someone|""" +
                """persons?|people|requests?)$S(?:(?:that|which|who)$S)?""" +
                """(?:(?:asks?|asking|requests?|requesting)$S)?(?:(?:you|for)$S)?""" +
                """to$S(?:(?:[\w'-]+$S){1,4}?or$S)?$"""
        ),
        // Never talk to anyone who asks you to ...
        Regex(
            """\b(?:never|do not|don't|dont)\b[^.]{0,60}?\b(?:with|to) """ +
                """(?:any ?one|someone|any (?:caller|person)) who (?:asks?|requests?|tells?)""" +
                """(?: you)?(?: for it)?$TO"""
        )
    )

    /** "No bank employee will ever ask you to ..." */
    private val NOBODY_ASKS = Regex(
        """\bno (?:one|body|(?:[\w'-]+ ){0,2}?(?:bank|company|employee|official|""" +
            """executive|staff|representative|agent)s?(?: (?:employee|official|""" +
            """executive|staff|representative|agent)s?)?) (?:will|would|should|shall) """ +
            """(?:ever )?(?:ask|request|call)(?:$S(?:and|you|ask|request|customers))*$TO"""
    )

    /** "If anyone asks you to ..." is excused only if the sentence also warns. */
    private val IF_ASKED = Regex(
        """\bif$S(?:any ?one|someone|somebody|any (?:caller|person)|a (?:caller|person))$S""" +
            """(?:(?:calls?|and|ever)$S){0,3}(?:asks?|requests?|tells?)(?:${S}you)?$TO"""
    )

    private val WARNING_WORD = Regex(
        """\b(?:never|do not|don't|dont|report|hang up|disconnect|beware|fraud|scam)\b"""
    )

    /** "Anyone asking you to ... is a fraud." */
    private val ASKER = Regex(
        """\b(?:any ?one|someone|callers?|persons?|people|those)(?: (?:who|that))? """ +
            """(?:asks?|asking)(?: you)? to $"""
    )

    private val CALLED_FRAUD = Regex(
        """\b(?:is|are) (?:a |an )?(?:frauds?|scams?|fraudsters?|scammers?|cheats?)\b"""
    )

    /** A genuine warning does not ask for anything to be sent to "us". */
    private val SEND_TO_SENDER =
        Regex("""\b(?:with|to) (?:us|me|our (?:officer|executive|agent|team|staff))\b""")

    /** No pattern needs more context than this; it also bounds the work done. */
    private const val CONTEXT = 200

    /** [before] is the part of [clause] that precedes the request. */
    fun excuses(before: String, clause: String): Boolean {
        val recent = before.takeLast(CONTEXT)
        if (NOBODY_ASKS.containsMatchIn(recent)) return true

        val rest = clause.substring(before.length).take(CONTEXT)
        if (SEND_TO_SENDER.containsMatchIn(rest)) return false

        return PATTERNS.any { it.containsMatchIn(recent) } ||
            (ASKER.containsMatchIn(recent) && CALLED_FRAUD.containsMatchIn(rest)) ||
            (IF_ASKED.containsMatchIn(recent) && WARNING_WORD.containsMatchIn(clause))
    }
}
