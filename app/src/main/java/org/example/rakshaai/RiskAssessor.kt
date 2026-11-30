package org.example.rakshaai

import java.util.Locale

enum class RiskLevel(val title: String) {
    HIGH("Risk Level: HIGH RISK — PHISHING WARNING SIGNS"),
    SUSPICIOUS("Risk Level: SUSPICIOUS — VERIFY BEFORE ACTING"),
    LIKELY_SPAM("Risk Level: LIKELY SPAM — NO SPECIFIC PHISHING SIGN FOUND"),
    UNCERTAIN("Risk Level: UNCERTAIN — NOT ENOUGH EVIDENCE EITHER WAY"),
    LOW("Risk Level: LOW — NO WARNING SIGNS DETECTED")
}

data class Assessment(
    val level: RiskLevel,
    val prediction: SMSClassifier.Prediction,
    val urls: List<URLDetector.URLResult>,
    val signals: MessageSignals,
    /** Verified findings only. Safe to give to the language model. */
    val evidence: List<String>,
    val summary: String,
    val recommendations: List<String>
) {
    /** The language model is used only when there is concrete evidence to explain. */
    val allowsAiExplanation: Boolean
        get() = evidence.isNotEmpty() &&
            (level == RiskLevel.HIGH || level == RiskLevel.SUSPICIOUS)

    /** Deterministic report shown in the explanation panel. */
    fun report(): String {
        val out = StringBuilder()
        out.append(
            "SMS spam-model score: %.2f%%".format(Locale.US, prediction.probability * 100)
        )
        out.append("\n(Similarity to spam in the training data. Not a fraud probability.)")
        if (prediction.limitedCoverage) {
            out.append("\nThe model recognises few words here, so its score is unreliable.")
        }

        out.append("\n\nAssessment:\n").append(summary)

        out.append("\n\nWarning signs found:")
        if (evidence.isEmpty()) {
            out.append("\nNone by the current checks. This does not guarantee safety.")
        } else {
            evidence.forEach { out.append("\n• ").append(it) }
        }

        if (urls.isEmpty()) {
            out.append("\n\nURL Analysis: No URLs detected.")
        } else {
            out.append("\n\nURL Analysis (links are never opened):")
            urls.forEach { result ->
                val details = if (result.indicators.isEmpty()) {
                    "No obvious structural warning signs detected."
                } else {
                    result.indicators.joinToString("; ")
                }
                out.append("\nURL: ").append(result.url)
                    .append("\nLink check: ").append(result.riskLevel)
                    .append("\nNotes: ").append(details)
            }
        }
        return out.toString()
    }
}

class RiskAssessor(
    private val classify: (String) -> SMSClassifier.Prediction,
    private val urlDetector: URLDetector = URLDetector(),
    private val signalDetector: MessageSignalDetector = MessageSignalDetector(urlDetector)
) {

    fun assess(message: String): Assessment {
        val prediction = classify(message)
        val urls = urlDetector.analyze(message)
        val signals = signalDetector.detect(message)
        val level = fuse(prediction, urls, signals)

        val evidence = signals.signals.map { it.type.description } +
            urls.flatMap { it.warnings }.distinct().map { "Link: $it" }

        return Assessment(
            level = level,
            prediction = prediction,
            urls = urls,
            signals = signals,
            evidence = evidence,
            summary = summaryFor(level, prediction, signals),
            recommendations = recommendationsFor(level, urls, signals)
        )
    }

    private fun fuse(
        prediction: SMSClassifier.Prediction,
        urls: List<URLDetector.URLResult>,
        signals: MessageSignals
    ): RiskLevel {
        val strong = signals.signals.any { it.type.strong } ||
            urls.any { it.severity == URLDetector.Severity.STRONG }

        val pressure = signals.has(SignalType.THREAT) || signals.has(SignalType.REWARD_LURE)
        val channel = urls.isNotEmpty() || signals.has(SignalType.PHONE_CALLBACK)
        val action = channel || signals.has(SignalType.PAYMENT_REQUEST)

        val weak = pressure ||
            signals.has(SignalType.PAYMENT_REQUEST) ||
            urls.any { it.severity == URLDetector.Severity.WEAK } ||
            (signals.has(SignalType.URGENCY) && channel)

        return when {
            strong || (pressure && action) -> RiskLevel.HIGH
            weak -> RiskLevel.SUSPICIOUS
            prediction.probability >= HIGH_SCORE -> RiskLevel.LIKELY_SPAM
            prediction.probability >= LOW_SCORE || prediction.limitedCoverage -> RiskLevel.UNCERTAIN
            else -> RiskLevel.LOW
        }
    }

    private fun summaryFor(
        level: RiskLevel,
        prediction: SMSClassifier.Prediction,
        signals: MessageSignals
    ): String {
        val text = when (level) {
            RiskLevel.HIGH ->
                "This message shows warning signs commonly used in phishing. " +
                    "That is not proof of fraud, but do not act on it without independent verification."
            RiskLevel.SUSPICIOUS ->
                "This message contains something worth checking. " +
                    "It may be genuine; confirm it through an official channel first."
            RiskLevel.LIKELY_SPAM ->
                "The wording strongly resembles spam, but no specific phishing sign was found."
            RiskLevel.UNCERTAIN ->
                "There is no clear evidence of phishing. The model score alone cannot " +
                    "decide whether this message is genuine."
            RiskLevel.LOW ->
                "The model score is low and no warning sign was found."
        }
        val otpNote = if (signals.mentionsSecret && !signals.has(SignalType.SECRET_REQUEST)) {
            " It mentions an OTP, PIN or password; mentioning one is not by itself a scam sign."
        } else {
            ""
        }
        return text + otpNote
    }

    private fun recommendationsFor(
        level: RiskLevel,
        urls: List<URLDetector.URLResult>,
        signals: MessageSignals
    ): List<String> {
        val advice = mutableListOf<String>()
        val risky = level == RiskLevel.HIGH || level == RiskLevel.SUSPICIOUS

        if (signals.mentionsSecret || signals.has(SignalType.SECRET_REQUEST)) {
            advice.add(
                "Never share an OTP, UPI PIN or password with anyone, " +
                    "even someone claiming to be your bank."
            )
        }
        if (signals.signals.any { it.type == SignalType.SECRET_REQUEST && "pin" in it.matchedText }) {
            advice.add("You never need to enter a UPI PIN to receive money.")
        }
        if (signals.has(SignalType.REMOTE_ACCESS)) {
            advice.add(
                "Do not install the app. If you already did, disconnect the internet, " +
                    "remove it and contact your bank."
            )
        }
        if (risky && urls.isNotEmpty()) {
            advice.add("Do not open the link. Use the official app or type the official address yourself.")
        }
        if (signals.has(SignalType.PAYMENT_REQUEST)) {
            advice.add("Do not pay until you have confirmed the charge in the official app or website.")
        }
        if (signals.has(SignalType.REWARD_LURE)) {
            advice.add("Do not pay or give personal details to claim a prize or reward.")
        }
        if (risky && signals.has(SignalType.PHONE_CALLBACK)) {
            advice.add("Do not use the number in the message. Use the one on your card, bill or official website.")
        }
        if (risky) {
            advice.add("If you already paid or shared details, contact your bank now and call 1930 (cybercrime helpline).")
        }

        when (level) {
            RiskLevel.LIKELY_SPAM ->
                advice.add("Avoid replying or following instructions in unexpected promotions.")
            RiskLevel.UNCERTAIN ->
                advice.add("If you did not expect this message, check it through the sender's official app or website.")
            RiskLevel.LOW ->
                advice.add("No immediate action is indicated. Stay cautious with unexpected requests.")
            else -> if (advice.isEmpty()) {
                advice.add("Verify the message through an official channel before acting.")
            }
        }
        return advice
    }

    companion object {
        // Produced by ml/select_thresholds.py from de-duplicated TRAINING data.
        // Re-run it whenever sms_model.json changes.
        const val LOW_SCORE = 0.25
        const val HIGH_SCORE = 0.72
    }
}
