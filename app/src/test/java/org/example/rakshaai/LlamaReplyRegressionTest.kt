package org.example.rakshaai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the Samsung sweep.
 *
 * llama_replies.tsv holds one reply per line. To lock in real behaviour, paste
 * the text after "raw=" from logcat as a new line with source "device".
 */
class LlamaReplyRegressionTest {

    private val messages = mapOf(
        "S03" to "You have received Rs 2000 cashback. Enter your UPI PIN to receive the money.",
        "S04" to "Bank security alert: Reply with your password and verification code to prevent account closure.",
        "OTP" to "Congratulations! You have won Rs. 50000. Share your bank OTP immediately to claim your reward.",
        "URL" to "URGENT: Your bank account will be blocked today. Verify immediately at http://secure-bank-login@192.0.2.10/verify",
        "KYC" to "Dear customer your KYC has expired. Update now at bit.ly/kyc-now to avoid suspension.",
        "POWER" to "Your electricity will be disconnected tonight at 9.30 pm. Contact officer 9876543210 immediately.",
        "REMOTE" to "Install AnyDesk so our executive can fix your bank account.",
        "PARCEL" to "Your parcel is on hold. Pay Rs 25 redelivery fee at http://example.com/pay",
        "FEE" to "Pay the processing fee of Rs 499 today to release your loan.",
        "CARD" to "Please reply with your card number and CVV to continue.",
        "PRIZE" to "You have won a prize in our lucky draw."
    )

    private fun assess(id: String) = TestSupport.assessor.assess(messages.getValue(id))

    private fun verdict(id: String, reply: String) =
        SafeExplanation.rejectionReason(SafeExplanation.clean(reply), assess(id))

    @Test
    fun recordedRepliesGetTheExpectedVerdict() {
        val rows = TestSupport.resourceLines("llama_replies.tsv")!!
            .filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(rows.size >= 17)

        val failures = rows.mapNotNull { row ->
            val (id, expected, source, reply) = row.split('\t', limit = 4)
            val reason = verdict(id, reply)
            val actual = if (reason == null) "accept" else "reject"
            if (actual == expected) null else "$id ($source) wanted $expected, got ${reason ?: "accept"}: $reply"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun factsNameTheSubjectTheModelMustDiscuss() {
        mapOf(
            "OTP" to "OTP",
            "KYC" to "KYC",
            "POWER" to "electricity",
            "PARCEL" to "parcel",
            "URL" to "account",
            "S03" to "UPI PIN",
            "CARD" to "card",
            "PRIZE" to "prize"
        ).forEach { (id, word) ->
            val prompt = SafeExplanation.buildPrompt(assess(id))
            val notes = prompt.substringAfter("Notes:").substringBefore("<|eot_id|>")
            assertTrue("$id notes lack $word: $notes", notes.contains(word))
        }
    }

    @Test
    fun pronounRequestStillNamesTheSecret() {
        val result = TestSupport.assessor.assess(
            "Your OTP is 4455. Share it with our executive to stop the charge."
        )
        assertTrue(SafeExplanation.reasons(result).first().contains("OTP"))
    }

    @Test
    fun rejectsRepliesThatUrgeHaste() {
        listOf(
            "Act quickly, but check first.",
            "so act quickly and check the electricity bill.",
            "you should pay the electricity bill immediately.",
            "the electricity may be cut. Don't delay.",
            "the electricity may be cut, so contact the office right away.",
            "the sms pushes you, but act now to keep your electricity.",
            "check your electricity account as soon as possible."
        ).forEach { assertEquals(it, "urges the reader to hurry", verdict("POWER", it)) }
    }

    @Test
    fun allowsReportingOrWarningAgainstHaste() {
        listOf(
            "it pushes you to act quickly about an electricity disconnection.",
            "the sender wants you to pay immediately by warning that electricity will be cut.",
            "of an electricity warning. Do not act quickly before checking.",
            "of an electricity warning, and there is no need to rush or to act now.",
            "it uses pressure to act fast about your power supply."
        ).forEach { assertNull(it, verdict("POWER", it)) }
    }

    @Test
    fun genericAdviceIsNotEnough() {
        val generic = "it is important to be careful and check with the official website or app."
        messages.keys.forEach { assertNotNull(it, verdict(it, generic)) }
    }

    @Test
    fun essentialFindingsMustAllBeNamed() {
        assertEquals(
            "does not address: payment",
            verdict("PARCEL", "it says your parcel delivery has a problem.")
        )
        assertEquals(
            "does not address: delivery problem",
            verdict("PARCEL", "it asks you for a fee that may be hard to get back.")
        )
        assertEquals(
            "does not address: account threat",
            verdict("URL", "the link has a numeric address, so protect your account.")
        )
    }

    /** Mirrors the assertions in ClassifierDeviceParityTest so they also run on the PC. */
    @Test
    fun deviceTestExpectationsHold() {
        val scam = TestSupport.assessor.assess("Share your OTP now at http://192.0.2.10/x")
        assertNull(
            SafeExplanation.rejectionReason(
                "Never share your OTP with anyone. The link is a warning sign.",
                scam
            )
        )
        assertEquals(
            "urges the reader to hurry",
            SafeExplanation.rejectionReason("Act quickly, but check the OTP link first.", scam)
        )
    }
}
