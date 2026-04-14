package com.auctorserv.inference

import android.content.Context
import android.util.Log
import com.auctorserv.data.InferenceBackend
import com.auctorserv.data.ModelInfo
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message as LiteRtMessage
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInference.LlmInferenceOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "LlmManager"

/**
 * Wraps MediaPipe LLM Inference (for .task files) and LiteRT-LM Engine
 * (for .litertlm files) to provide coroutine-friendly model loading and
 * streaming text generation.
 *
 * Thread-safety: Neither backend is thread-safe. All calls are serialised
 * via [isGenerating] and run on [Dispatchers.Default].
 */
class LlmManager(private val context: Context) {

    // MediaPipe backend — used for .task model files
    private var llmInference: LlmInference? = null

    // LiteRT-LM backend — used for .litertlm model files (e.g. Gemma 4)
    private var litertLmEngine: Engine? = null

    private var loadedModelId: String? = null
    private val isGenerating = AtomicBoolean(false)

    val isModelLoaded: Boolean get() = llmInference != null || litertLmEngine != null

    // ── Model lifecycle ────────────────────────────────────────────────────────

    /**
     * Loads the given [model] file into memory. Calling this while a model is
     * already loaded will unload the previous one first.
     *
     * Files ending in `.litertlm` are loaded via the LiteRT-LM [Engine] API.
     * All other files (`.task`) are loaded via MediaPipe [LlmInference].
     */
    suspend fun loadModel(model: ModelInfo, modelFilePath: String): Result<Unit> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (isGenerating.get()) {
                    error("Cannot swap model while inference is in progress")
                }

                unloadModel()

                val file = java.io.File(modelFilePath)
                if (!file.exists()) {
                    error("Model file not found at $modelFilePath")
                }
                val sizeMb = file.length() / 1_048_576L
                Log.i(TAG, "Loading model: ${model.id} from $modelFilePath ($sizeMb MB)")

                if (file.length() < 1024 * 1024) {
                    // Very small file likely means it's an error page or LFS pointer
                    val content = file.readText().take(200)
                    Log.e(TAG, "Model file is suspiciously small (${file.length()} bytes). Content: $content")
                    error("Model file is corrupted or incomplete. Please delete and redownload.")
                }

                if (modelFilePath.endsWith(".litertlm")) {
                    val backend = when (model.backend) {
                        InferenceBackend.GPU -> Backend.GPU()
                        InferenceBackend.CPU -> Backend.CPU()
                    }
                    val engineConfig = EngineConfig(
                        modelPath = modelFilePath,
                        backend = backend,
                        cacheDir = context.cacheDir.path
                    )
                    val engine = Engine(engineConfig)
                    engine.initialize()
                    litertLmEngine = engine
                } else {
                    val options = LlmInferenceOptions.builder()
                        .setModelPath(modelFilePath)
                        .setMaxTokens(1024)
                        .setPreferredBackend(
                            when (model.backend) {
                                InferenceBackend.GPU -> LlmInference.Backend.GPU
                                InferenceBackend.CPU -> LlmInference.Backend.CPU
                            }
                        )
                        .build()
                    llmInference = LlmInference.createFromOptions(context, options)
                }

                loadedModelId = model.id
                Log.i(TAG, "Model loaded: ${model.id}")
                Unit
            }
        }

    /** Releases the currently loaded model and frees native memory. */
    suspend fun unloadModel() = withContext(Dispatchers.Default) {
        llmInference?.close()
        llmInference = null
        litertLmEngine?.close()
        litertLmEngine = null
        loadedModelId = null
        Log.i(TAG, "Model unloaded")
    }

    fun getLoadedModelId(): String? = loadedModelId

    // ── Inference ──────────────────────────────────────────────────────────────

    /**
     * Streams generated tokens as a [Flow].
     *
     * For MediaPipe (.task) models, [prompt] is the fully-formatted instruction
     * string (see [PromptFormatter]).
     *
     * For LiteRT-LM (.litertlm) models, [messages] should be provided so the
     * engine can apply its own built-in chat template correctly. If [messages]
     * is omitted the raw [prompt] string is sent as a single user turn.
     *
     * Only one generation may be active at a time; a second call while one is
     * in flight will fail immediately with [IllegalStateException].
     */
    fun generateFlow(
        prompt: String,
        messages: List<PromptFormatter.ChatMessage>? = null
    ): Flow<String> {
        return when {
            litertLmEngine != null -> litertLmFlow(messages
                ?: listOf(PromptFormatter.ChatMessage("user", prompt)))
            llmInference != null  -> mediaPipeFlow(prompt)
            else -> flow { throw IllegalStateException("No model loaded") }
        }
    }

    private fun mediaPipeFlow(prompt: String): Flow<String> = callbackFlow {
        val inference = llmInference!!

        if (!isGenerating.compareAndSet(false, true)) {
            throw IllegalStateException("A generation is already in progress")
        }

        try {
            inference.generateResponseAsync(prompt) { partialResult, done ->
                if (partialResult.isNotEmpty()) {
                    trySend(partialResult)
                }
                if (done) {
                    isGenerating.set(false)
                    close()
                }
            }
        } catch (e: Exception) {
            isGenerating.set(false)
            close(e)
        }

        awaitClose {
            // If the consumer cancels early, mark generation as finished.
            isGenerating.set(false)
        }
    }.flowOn(Dispatchers.Default)

    private fun litertLmFlow(messages: List<PromptFormatter.ChatMessage>): Flow<String> =
        flow {
            val engine = litertLmEngine
                ?: throw IllegalStateException("No LiteRT-LM model loaded")

            if (!isGenerating.compareAndSet(false, true)) {
                throw IllegalStateException("A generation is already in progress")
            }

            try {
                val systemContent = messages.firstOrNull { it.role == "system" }?.content
                val turns = messages.filter { it.role == "user" || it.role == "assistant" }

                val lastUserContent = turns.lastOrNull { it.role == "user" }?.content
                    ?: error("No user message found in the conversation")

                val history = turns.dropLast(1)

                val config = ConversationConfig(
                    systemInstruction = if (!systemContent.isNullOrBlank())
                        Contents.of(systemContent) else null,
                    initialMessages = history.map { msg ->
                        when (msg.role) {
                            "assistant" -> LiteRtMessage.model(msg.content)
                            else        -> LiteRtMessage.user(msg.content)
                        }
                    }
                )

                engine.createConversation(config).use { conversation ->
                    conversation.sendMessageAsync(lastUserContent)
                        .collect { message ->
                            val text = message.toString()
                            if (text.isNotEmpty()) emit(text)
                        }
                }
            } finally {
                isGenerating.set(false)
            }
        }.flowOn(Dispatchers.Default)
}

// ── Prompt formatting ──────────────────────────────────────────────────────────

/**
 * Converts a list of OpenAI-style chat messages into the model-specific
 * instruction format expected by the LiteRT task file.
 */
object PromptFormatter {

    data class ChatMessage(val role: String, val content: String)

    fun format(messages: List<ChatMessage>, modelId: String): String = when {
        modelId.contains("gemma")      -> formatGemma(messages)
        modelId.contains("qwen")       -> formatChatML(messages)
        modelId.contains("tinyllama")  -> formatTinyLlama(messages)
        else                           -> formatGeneric(messages)
    }

    /**
     * Gemma IT chat template:
     * <start_of_turn>user\n{content}<end_of_turn>\n<start_of_turn>model\n
     */
    private fun formatGemma(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        val systemContent = messages.firstOrNull { it.role == "system" }?.content

        val turns = messages.filter { it.role == "user" || it.role == "assistant" }
        turns.forEachIndexed { index, msg ->
            when (msg.role) {
                "user" -> {
                    sb.append("<start_of_turn>user\n")
                    // Prepend system prompt to the very first user turn
                    if (index == 0 && !systemContent.isNullOrBlank()) {
                        sb.append(systemContent).append("\n\n")
                    }
                    sb.append(msg.content).append("<end_of_turn>\n")
                }
                "assistant" -> {
                    sb.append("<start_of_turn>model\n")
                    sb.append(msg.content).append("<end_of_turn>\n")
                }
            }
        }
        // Open-ended model turn for the response
        sb.append("<start_of_turn>model\n")
        return sb.toString()
    }

    /**
     * Phi-2 instruction format:
     * Instruct: {content}\nOutput:
     */
    private fun formatPhi(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        val systemContent = messages.firstOrNull { it.role == "system" }?.content
        if (!systemContent.isNullOrBlank()) {
            sb.append(systemContent).append("\n\n")
        }
        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { msg ->
            when (msg.role) {
                "user"      -> sb.append("Instruct: ").append(msg.content).append("\n")
                "assistant" -> sb.append("Output: ").append(msg.content).append("\n")
            }
        }
        sb.append("Output:")
        return sb.toString()
    }

    /**
     * Falcon / generic instruction format:
     * User: {content}\nAssistant:
     */
    private fun formatFalcon(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        val systemContent = messages.firstOrNull { it.role == "system" }?.content
        if (!systemContent.isNullOrBlank()) {
            sb.append(systemContent).append("\n\n")
        }
        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { msg ->
            when (msg.role) {
                "user"      -> sb.append("User: ").append(msg.content).append("\n")
                "assistant" -> sb.append("Assistant: ").append(msg.content).append("\n")
            }
        }
        sb.append("Assistant:")
        return sb.toString()
    }

    /**
     * ChatML format used by Qwen2.5 and similar models:
     * <|im_start|>role\n{content}<|im_end|>\n
     */
    private fun formatChatML(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        messages.forEach { msg ->
            sb.append("<|im_start|>").append(msg.role).append("\n")
            sb.append(msg.content).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }

    /**
     * TinyLlama chat template (Zephyr-style):
     * <|system|>\n{content}</s>\n<|user|>\n{content}</s>\n<|assistant|>\n
     */
    private fun formatTinyLlama(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        messages.forEach { msg ->
            when (msg.role) {
                "system"    -> sb.append("<|system|>\n").append(msg.content).append("</s>\n")
                "user"      -> sb.append("<|user|>\n").append(msg.content).append("</s>\n")
                "assistant" -> sb.append("<|assistant|>\n").append(msg.content).append("</s>\n")
            }
        }
        sb.append("<|assistant|>\n")
        return sb.toString()
    }

    private fun formatGeneric(messages: List<ChatMessage>): String =
        formatFalcon(messages)
}
