package org.example.rakshaai

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on the phone, where regex and Unicode behaviour come from Android (ICU)
 * and can differ from the desktop JVM used by the unit tests.
 */
@RunWith(AndroidJUnit4::class)
class ClassifierDeviceParityTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun matchesScikitLearnOnDevice() {
        val classifier = SMSClassifier(instrumentation.targetContext)
        instrumentation.context.assets.open("parity_vectors.tsv")
            .bufferedReader()
            .forEachLine { line ->
                val (expected, encoded) = line.split('\t', limit = 2)
                val message = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
                assertEquals(message, expected.toDouble(), classifier.predictSpamProbability(message), 1e-9)
            }
    }

    /** Detector and prompt patterns must compile and behave on Android's regex engine. */
    @Test
    fun detectorsWorkOnDevice() {
        val classifier = SMSClassifier(instrumentation.targetContext)
        val assessor = RiskAssessor(classifier::predict)

        val scam = assessor.assess("Share your OTP now at http://192.0.2.10/x")
        assertEquals(RiskLevel.HIGH, scam.level)
        assertEquals(
            null,
            SafeExplanation.rejectionReason(
                "Never share your OTP with anyone. The link is a warning sign.",
                scam
            )
        )
        assertEquals(
            "urges the reader to hurry",
            SafeExplanation.rejectionReason("Act quickly, but check the OTP link first.", scam)
        )
        val normal = assessor.assess("Your OTP is 482913. Do not share it with anyone.")
        assertEquals(false, normal.allowsAiExplanation)
    }
}
