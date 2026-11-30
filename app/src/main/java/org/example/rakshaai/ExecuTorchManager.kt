package org.example.rakshaai

import org.pytorch.executorch.extension.llm.LlmCallback
import org.pytorch.executorch.extension.llm.LlmModule
import java.io.File
import java.util.concurrent.Executors

/**
 * One Llama instance per process. All native calls run on a single thread, so the
 * model is never loaded twice and never used concurrently.
 *
 * Callbacks are invoked on that background thread.
 */
class ExecuTorchManager private constructor() {

    enum class State { NOT_LOADED, LOADING, READY, FAILED }

    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "rakshaai-llama")
    }

    private var module: LlmModule? = null // only touched on the executor thread

    @Volatile
    var state: State = State.NOT_LOADED
        private set

    /** Safe to call repeatedly. A failed load is retried on the next call. */
    @Synchronized
    fun loadModelAsync(
        modelPath: String,
        tokenizerPath: String,
        onDone: (Result<Long>) -> Unit = {}
    ) {
        if (state == State.LOADING || state == State.READY) return
        state = State.LOADING

        executor.execute {
            val result = runCatching {
                require(File(modelPath).isFile) { "Model file not found" }
                require(File(tokenizerPath).isFile) { "Tokenizer file not found" }

                val start = System.nanoTime()
                val newModule = LlmModule(
                    LlmModule.MODEL_TYPE_TEXT,
                    modelPath,
                    tokenizerPath,
                    0.0f,
                    emptyList<String>()
                )
                // In 1.1.0 load() throws on failure; the status check is a second guard.
                try {
                    val status = newModule.load()
                    check(status == 0) { "Llama loading failed with code: $status" }
                } catch (e: Throwable) {
                    newModule.resetNative() // free native memory before any retry
                    throw e
                }
                module = newModule
                (System.nanoTime() - start) / 1_000_000
            }
            state = if (result.isSuccess) State.READY else State.FAILED
            onDone(result)
        }
    }

    /** [onComplete] is called exactly once. */
    fun generateAsync(prompt: String, onComplete: (Result<String>) -> Unit) {
        executor.execute {
            onComplete(runCatching { generate(prompt) })
        }
    }

    private fun generate(prompt: String): String {
        val loaded = checkNotNull(module) { "Llama model has not been loaded" }
        val response = StringBuilder()

        val callback = object : LlmCallback {
            override fun onResult(result: String) {
                response.append(result)
            }

            override fun onStats(stats: String) {
                // Statistics are not needed by the UI.
            }
        }

        // Start every SMS with an empty KV cache. Without this the position keeps
        // advancing across scans until generation silently produces nothing.
        loaded.resetContext()

        // SEQUENCE_LENGTH is prompt tokens plus new tokens.
        val status = loaded.generate(prompt, SEQUENCE_LENGTH, callback, false)
        check(status == 0) { "Generation failed with code: $status" }

        // The 1.1.0 JNI layer returns 0 even when the runner reports an error,
        // so an empty reply has to be treated as a failure.
        check(response.isNotBlank()) { "The model returned no text" }
        return response.toString()
    }

    companion object {
        private const val SEQUENCE_LENGTH = 512

        val shared: ExecuTorchManager by lazy { ExecuTorchManager() }
    }
}
