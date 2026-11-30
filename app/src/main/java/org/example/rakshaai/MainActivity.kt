package org.example.rakshaai

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var assessor: RiskAssessor
    private lateinit var scanButton: Button
    private lateinit var riskResult: TextView
    private lateinit var explanationText: TextView
    private lateinit var recommendationText: TextView

    private val llama = ExecuTorchManager.shared

    /** Identifies the latest scan so that late AI replies cannot update a newer one. */
    private var scanId = 0
    private var lastScannedMessage: String? = null
    private var scanLabel: CharSequence = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val messageInput = findViewById<EditText>(R.id.messageInput)
        scanButton = findViewById(R.id.scanButton)
        scanLabel = scanButton.text
        riskResult = findViewById(R.id.riskResult)
        explanationText = findViewById(R.id.explanationText)
        recommendationText = findViewById(R.id.recommendationText)

        // 1. Offline classifier and detectors
        try {
            val classifier = SMSClassifier(this)
            assessor = RiskAssessor(classifier::predict)
        } catch (e: Exception) {
            Log.e(TAG, "Classifier loading failed", e)
            riskResult.text = "Scanner unavailable"
            explanationText.text = "The SMS model could not be loaded. Please reinstall the app."
            scanButton.isEnabled = false
            return
        }

        // 2. Llama loads once per process, in the background
        loadLlama()

        // 3. Scanning
        scanButton.setOnClickListener {
            val message = messageInput.text.toString().trim()
            if (message.isEmpty()) {
                scanId++
                lastScannedMessage = null
                riskResult.text = "Please enter a message"
                explanationText.text = "No message provided."
                recommendationText.text = "Paste an SMS to begin."
                return@setOnClickListener
            }
            scan(message)
        }

        // A result must never stay on screen next to a different message
        messageInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearStaleResult(s?.toString().orEmpty().trim())
            }
        })

        // Restore the result after rotation or other activity re-creation
        savedInstanceState?.getString(KEY_MESSAGE)?.let { scan(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_MESSAGE, lastScannedMessage)
    }

    private fun loadLlama() {
        llama.loadModelAsync(
            File(filesDir, "llama/Llama-3.2-1B-Instruct-SpinQuant_INT4_EO8.pte").absolutePath,
            File(filesDir, "llama/tokenizer.model").absolutePath
        ) { result ->
            result
                .onSuccess { Log.d(TAG, "Llama model load time: $it ms") }
                .onFailure { Log.e(TAG, "Llama loading failed", it) }
        }
    }

    private fun clearStaleResult(currentText: String) {
        val scanned = lastScannedMessage ?: return
        if (currentText == scanned) return

        scanId++ // a pending AI reply belongs to the old message
        lastScannedMessage = null
        riskResult.text = "Risk Level: Not scanned"
        explanationText.text = "The message changed. Tap SCAN MESSAGE for a new result."
        recommendationText.text = ""
    }

    private fun scan(message: String) {
        val currentScan = ++scanId
        lastScannedMessage = message

        // Deterministic result first. The AI text can only be appended below it.
        val startTime = System.nanoTime()
val assessment = assessor.assess(message)
val analysisMs = (System.nanoTime() - startTime) / 1_000_000.0
Log.d(TAG, "SMS analysis time: %.3f ms".format(java.util.Locale.US, analysisMs))
        // Identifies repeated inputs in Logcat without logging the message itself
        Log.d(
            TAG,
            "Scan $currentScan: length=${message.length} " +
                "id=${Integer.toHexString(message.hashCode())} level=${assessment.level}"
        )
        val report = if (assessment.allowsAiExplanation) {
            assessment.report() + "\n\n" + SafeExplanation.explanation(assessment)
        } else {
            assessment.report()
        }

        riskResult.text = assessment.level.title
        recommendationText.text =
            assessment.recommendations.joinToString("\n") { "â€¢ $it" }

        if (true) {
            explanationText.text = report
            return
        }

        when (llama.state) {
            ExecuTorchManager.State.READY -> explainWithLlama(currentScan, assessment, report)

            ExecuTorchManager.State.FAILED -> {
                explanationText.text = "$report\n\nAI explanation unavailable " +
                    "(the model could not be loaded). The findings above are complete."
                loadLlama() // retry for a later scan
            }

            else -> {
                explanationText.text = "$report\n\nThe AI model is still loading. " +
                    "The findings above are complete; scan again for an AI explanation."
                loadLlama()
            }
        }
    }

    private fun explainWithLlama(currentScan: Int, assessment: Assessment, report: String) {
        explanationText.text = "$report\n\nGenerating AI explanation..."
        scanButton.isEnabled = false
        scanButton.text = "WAIT â€” WRITING AI TEXT"

        val startTime = System.nanoTime()

        llama.generateAsync(SafeExplanation.buildPrompt(assessment)) { result ->
            val elapsedMs = (System.nanoTime() - startTime) / 1_000_000
            Log.d(TAG, "Llama generation time: $elapsedMs ms")

            val aiSection = result.fold(
                onSuccess = { raw ->
                    val text = SafeExplanation.clean(raw)
                    val reason = SafeExplanation.rejectionReason(text, assessment)
                    if (reason == null) {
                        "AI-generated rewording (Llama, may contain mistakes; " +
                            "it does not change the risk level):\n$text"
                    } else {
                        Log.w(TAG, "AI explanation withheld: $reason")
                        "No AI wording was added. The explanation above is complete."
                    }
                },
                onFailure = { error ->
                    Log.e(TAG, "Llama generation failed", error)
                    "AI explanation unavailable. Rely on the findings above."
                }
            )

            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                scanButton.isEnabled = true
                scanButton.text = scanLabel
                // A newer state owns the screen; drop the late reply
                if (currentScan != scanId) return@runOnUiThread
                explanationText.text = "$report\n\n$aiSection"
            }
        }
    }

    private companion object {
        const val TAG = "RakshaAI"
        const val KEY_MESSAGE = "last_scanned_message"
    }
}
