package org.example.rakshaai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs the real model over messages covering each finding type and logs every
 * raw reply and verdict. A pass means generation ran; a person must still read
 * the accepted replies.
 */
@RunWith(AndroidJUnit4::class)
class LlamaExplanationDeviceTest {

    private val cases = listOf(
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
        "PRIZE" to "Annual day prize distribution is on Friday."
    )

    @Test
    fun sweepExplanations() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val classifier = SMSClassifier(context)
        val assessor = RiskAssessor(classifier::predict)
        val llama = ExecuTorchManager.shared

        val loaded = CountDownLatch(1)
        var load: Result<Long>? = null
        llama.loadModelAsync(
            File(context.filesDir, "llama/Llama-3.2-1B-Instruct-SpinQuant_INT4_EO8.pte").absolutePath,
            File(context.filesDir, "llama/tokenizer.model").absolutePath
        ) {
            load = it
            loaded.countDown()
        }
        assertTrue("Model load timed out", loaded.await(120, TimeUnit.SECONDS))
        load!!.getOrThrow()

        var accepted = 0
        var total = 0
        for ((id, message) in cases) {
            val assessment = assessor.assess(message)
            if (!assessment.allowsAiExplanation) continue

            val done = CountDownLatch(1)
            var reply: Result<String>? = null
            val start = System.nanoTime()
            llama.generateAsync(SafeExplanation.buildPrompt(assessment)) {
                reply = it
                done.countDown()
            }
            assertTrue("$id timed out", done.await(120, TimeUnit.SECONDS))
            val millis = (System.nanoTime() - start) / 1_000_000

            val raw = reply!!.getOrThrow()
            val text = SafeExplanation.clean(raw)
            val reason = SafeExplanation.rejectionReason(text, assessment)
            total++
            if (reason == null) accepted++

            Log.i(TAG, "$id ${millis}ms verdict=${reason ?: "ACCEPTED"}")
            Log.i(TAG, "$id raw=${raw.replace('\n', ' ')}")
        }
        Log.i(TAG, "accepted $accepted of $total")
    }

    private companion object {
        const val TAG = "RakshaAI-sweep"
    }
}
