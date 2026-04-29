package com.auctorserv.server

import android.util.Log
import com.auctorserv.data.ModelRepository
import com.auctorserv.inference.LlmManager
import com.auctorserv.inference.PromptFormatter
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application as KtorApplication
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private const val TAG = "ApiServer"

/**
 * Embedded Ktor/CIO HTTP server that exposes an OpenAI-compatible REST API.
 *
 * Endpoints:
 *   GET  /v1/models                 – list downloaded (loaded) models
 *   POST /v1/chat/completions       – chat, optional SSE streaming
 *   GET  /health                    – health probe
 *   GET  /anthropic                 – Anthropic API root (avoids 404 from client probes)
 *   POST /anthropic/v1/messages     – Anthropic Messages API, optional SSE streaming
 */
class ApiServer(private val llmManager: LlmManager) {

    private var engine: ApplicationEngine? = null

    /** Port the server is currently bound to, or null if stopped. */
    var port: Int = DEFAULT_PORT
        private set

    val isRunning: Boolean get() = engine != null

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    fun start(port: Int = DEFAULT_PORT) {
        if (engine != null) return
        this.port = port
        engine = embeddedServer(CIO, host = "0.0.0.0", port = port) {
            configureServer()
        }.start(wait = false)
        Log.i(TAG, "Server started on port $port")
        ServerLogger.log("Server started on port $port")
    }

    fun stop() {
        engine?.stop(gracePeriodMillis = 1_000, timeoutMillis = 2_000)
        engine = null
        Log.i(TAG, "Server stopped")
        ServerLogger.log("Server stopped")
    }

    // ── Ktor application ───────────────────────────────────────────────────────

    private fun KtorApplication.configureServer() {
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            })
        }

        install(StatusPages) {
            status(HttpStatusCode.NotFound) { call, _ ->
                val path = call.request.path()
                Log.w(TAG, "Unknown route: $path")
                ServerLogger.log("404 $path")
                call.respond(
                    HttpStatusCode.NotFound,
                    ErrorResponse(ErrorDetail(message = "Unknown route: $path", type = "invalid_request_error"))
                )
            }
            exception<Throwable> { call, cause ->
                Log.e(TAG, "Unhandled error", cause)
                ServerLogger.log("ERROR ${cause.message}")
                call.respond(
                    HttpStatusCode.InternalServerError,
                    ErrorResponse(ErrorDetail(message = cause.message ?: "Internal server error"))
                )
            }
        }

        routing {
            // ── Health probe ───────────────────────────────────────────────────
            get("/health") {
                ServerLogger.log("GET /health")
                call.respondText("ok")
            }

            // ── List models ────────────────────────────────────────────────────
            get("/v1/models") {
                ServerLogger.log("GET /v1/models")
                val loadedId = llmManager.getLoadedModelId()
                val models = if (loadedId != null) {
                    listOf(
                        ModelObject(
                            id = loadedId,
                            created = System.currentTimeMillis() / 1000
                        )
                    )
                } else {
                    // Return all downloaded models even if none is loaded
                    ModelRepository.models.map { m ->
                        ModelObject(id = m.id, created = System.currentTimeMillis() / 1000)
                    }
                }
                call.respond(ModelsResponse(data = models))
            }

            // ── Chat completions ───────────────────────────────────────────────
            post("/v1/chat/completions") {
                ServerLogger.log("POST /v1/chat/completions")
                call.handleChatRequest()
            }

            // Alias for Vercel AI SDK and some other tools that expect /v1/completions or /v1/responses
            post("/v1/completions") {
                ServerLogger.log("POST /v1/completions")
                call.handleChatRequest()
            }

            post("/v1/responses") {
                ServerLogger.log("POST /v1/responses")
                call.handleChatRequest()
            }

            // ── Anthropic Messages API ─────────────────────────────────────────
            get("/anthropic") {
                ServerLogger.log("GET /anthropic")
                call.respondText("{\"type\":\"https://docs.anthropic.com/\"}", ContentType.Application.Json)
            }

            post("/anthropic/v1/messages") {
                ServerLogger.log("POST /anthropic/v1/messages")
                call.handleAnthropicRequest()
            }
        }
    }

    private suspend fun io.ktor.server.application.ApplicationCall.handleChatRequest() {
        val request = try {
            receive<ChatCompletionRequest>()
        } catch (e: Exception) {
            respond(
                HttpStatusCode.BadRequest,
                ErrorResponse(ErrorDetail(message = "Invalid request body: ${e.message}", type = "invalid_request_error"))
            )
            return
        }

        if (!llmManager.isModelLoaded) {
            respond(
                HttpStatusCode.ServiceUnavailable,
                ErrorResponse(ErrorDetail(message = "No model is currently loaded. Use the AuctorServ app to load a model.", type = "model_not_found"))
            )
            return
        }

        val rawMessages = request.messages.map {
            PromptFormatter.ChatMessage(role = it.role, content = it.content)
        }
        val prompt = PromptFormatter.format(
            messages = rawMessages,
            modelId = llmManager.getLoadedModelId() ?: request.model
        )

        val completionId = "chatcmpl-${UUID.randomUUID()}"
        val created = System.currentTimeMillis() / 1000

        if (request.stream) {
            handleStreamingResponse(request, prompt, rawMessages, completionId, created)
        } else {
            handleBlockingResponse(request, prompt, rawMessages, completionId, created)
        }
    }

    // ── Anthropic handler ─────────────────────────────────────────────────────

    private suspend fun io.ktor.server.application.ApplicationCall.handleAnthropicRequest() {
        val request = try {
            receive<AnthropicMessagesRequest>()
        } catch (e: Exception) {
            respond(
                HttpStatusCode.BadRequest,
                ErrorResponse(ErrorDetail(message = "Invalid request body: ${e.message}", type = "invalid_request_error"))
            )
            return
        }

        if (!llmManager.isModelLoaded) {
            respond(
                HttpStatusCode.ServiceUnavailable,
                ErrorResponse(ErrorDetail(message = "No model is currently loaded. Use the AuctorServ app to load a model.", type = "model_not_found"))
            )
            return
        }

        // Build message list, injecting system prompt as first message if present
        val rawMessages = buildList {
            if (!request.system.isNullOrEmpty()) {
                add(PromptFormatter.ChatMessage(role = "system", content = request.system))
            }
            request.messages.forEach {
                add(PromptFormatter.ChatMessage(role = it.role, content = it.content.anthropicContentText()))
            }
        }

        val prompt = PromptFormatter.format(
            messages = rawMessages,
            modelId = llmManager.getLoadedModelId() ?: request.model
        )

        val messageId = "msg_${UUID.randomUUID().toString().replace("-", "").take(24)}"
        val created = System.currentTimeMillis() / 1000

        if (request.stream) {
            handleAnthropicStreamingResponse(request, prompt, rawMessages, messageId, created)
        } else {
            handleAnthropicBlockingResponse(request, prompt, rawMessages, messageId, created)
        }
    }

    // ── Anthropic streaming (SSE) ──────────────────────────────────────────────

    private suspend fun io.ktor.server.application.ApplicationCall.handleAnthropicStreamingResponse(
        request: AnthropicMessagesRequest,
        prompt: String,
        rawMessages: List<PromptFormatter.ChatMessage>,
        messageId: String,
        created: Long
    ) {
        response.headers.append(HttpHeaders.ContentType, "text/event-stream; charset=utf-8")
        response.headers.append(HttpHeaders.CacheControl, "no-cache")
        response.headers.append(HttpHeaders.Connection, "keep-alive")
        response.headers.append("X-Accel-Buffering", "no")

        val serializer = Json { encodeDefaults = true }
        val promptTokens = (prompt.length / 4).coerceAtLeast(1)

        respondTextWriter(contentType = ContentType.Text.EventStream) {
            // message_start
            val startEvent = AnthropicMessageStartEvent(
                message = AnthropicStreamMessage(
                    id = messageId,
                    model = request.model,
                    usage = AnthropicUsage(inputTokens = promptTokens, outputTokens = 0)
                )
            )
            write("event: message_start\ndata: ${serializer.encodeToString(startEvent)}\n\n")
            flush()

            // content_block_start
            val blockStart = AnthropicContentBlockStartEvent(
                contentBlock = AnthropicContentBlockObj()
            )
            write("event: content_block_start\ndata: ${serializer.encodeToString(blockStart)}\n\n")

            // ping
            write("event: ping\ndata: ${serializer.encodeToString(AnthropicPingEvent())}\n\n")
            flush()

            // Token stream → content_block_delta events
            var outputTokens = 0
            llmManager.generateFlow(prompt, rawMessages)
                .catch { e ->
                    Log.e(TAG, "Anthropic generation error", e)
                    val errJson = serializer.encodeToString(
                        ErrorResponse(ErrorDetail(message = e.message ?: "Generation failed"))
                    )
                    write("data: $errJson\n\n")
                    flush()
                }
                .collect { token ->
                    outputTokens++
                    val deltaEvent = AnthropicContentBlockDeltaEvent(
                        delta = AnthropicTextDelta(text = token)
                    )
                    write("event: content_block_delta\ndata: ${serializer.encodeToString(deltaEvent)}\n\n")
                    flush()
                }

            // content_block_stop
            write("event: content_block_stop\ndata: ${serializer.encodeToString(AnthropicContentBlockStopEvent())}\n\n")

            // message_delta
            val messageDelta = AnthropicMessageDeltaEvent(
                delta = AnthropicStopDelta(),
                usage = AnthropicDeltaUsage(outputTokens = outputTokens)
            )
            write("event: message_delta\ndata: ${serializer.encodeToString(messageDelta)}\n\n")

            // message_stop
            write("event: message_stop\ndata: ${serializer.encodeToString(AnthropicMessageStopEvent())}\n\n")
            flush()
        }
    }

    // ── Anthropic blocking (non-streaming) ────────────────────────────────────

    private suspend fun io.ktor.server.application.ApplicationCall.handleAnthropicBlockingResponse(
        request: AnthropicMessagesRequest,
        prompt: String,
        rawMessages: List<PromptFormatter.ChatMessage>,
        messageId: String,
        created: Long
    ) {
        val sb = StringBuilder()
        llmManager.generateFlow(prompt, rawMessages)
            .catch { e -> throw e }
            .collect { token -> sb.append(token) }

        val responseText = sb.toString()
        val promptTokens = (prompt.length / 4).coerceAtLeast(1)
        val outputTokens = (responseText.length / 4).coerceAtLeast(0)

        respond(
            AnthropicMessagesResponse(
                id = messageId,
                content = listOf(AnthropicTextBlock(text = responseText)),
                model = request.model,
                usage = AnthropicUsage(inputTokens = promptTokens, outputTokens = outputTokens)
            )
        )
    }

    // ── OpenAI streaming (SSE) ────────────────────────────────────────────────

    private suspend fun io.ktor.server.application.ApplicationCall.handleStreamingResponse(
        request: ChatCompletionRequest,
        prompt: String,
        rawMessages: List<PromptFormatter.ChatMessage>,
        completionId: String,
        created: Long
    ) {
        response.headers.append(HttpHeaders.ContentType, "text/event-stream; charset=utf-8")
        response.headers.append(HttpHeaders.CacheControl, "no-cache")
        response.headers.append(HttpHeaders.Connection, "keep-alive")
        response.headers.append("X-Accel-Buffering", "no")

        val serializer = Json { encodeDefaults = true }

        respondTextWriter(contentType = ContentType.Text.EventStream) {
            // First chunk: role delta
            val roleChunk = ChatCompletionChunk(
                id = completionId,
                created = created,
                model = request.model,
                choices = listOf(
                    ChunkChoice(index = 0, delta = Delta(role = "assistant"))
                )
            )
            write("data: ${serializer.encodeToString(roleChunk)}\n\n")
            flush()

            // Token stream
            var completionTokens = 0
            llmManager.generateFlow(prompt, rawMessages)
                .catch { e ->
                    Log.e(TAG, "Generation error", e)
                    val errJson = serializer.encodeToString(
                        ErrorResponse(ErrorDetail(message = e.message ?: "Generation failed"))
                    )
                    write("data: $errJson\n\n")
                    flush()
                }
                .collect { token ->
                    completionTokens++
                    val chunk = ChatCompletionChunk(
                        id = completionId,
                        created = created,
                        model = request.model,
                        choices = listOf(
                            ChunkChoice(index = 0, delta = Delta(content = token))
                        )
                    )
                    write("data: ${serializer.encodeToString(chunk)}\n\n")
                    flush()
                }

            // Final chunk: finish_reason = stop
            val doneChunk = ChatCompletionChunk(
                id = completionId,
                created = created,
                model = request.model,
                choices = listOf(
                    ChunkChoice(index = 0, delta = Delta(), finishReason = "stop")
                )
            )
            write("data: ${serializer.encodeToString(doneChunk)}\n\n")

            // If stream_options.include_usage is true, send one last chunk with usage
            if (request.streamOptions?.includeUsage == true) {
                val promptTokens = (prompt.length / 4).coerceAtLeast(1)
                val usageChunk = ChatCompletionChunk(
                    id = completionId,
                    created = created,
                    model = request.model,
                    choices = emptyList(),
                    usage = Usage(
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        totalTokens = promptTokens + completionTokens
                    )
                )
                write("data: ${serializer.encodeToString(usageChunk)}\n\n")
            }

            write("data: [DONE]\n\n")
            flush()
        }
    }

    // ── Blocking (non-streaming) ───────────────────────────────────────────────

    private suspend fun io.ktor.server.application.ApplicationCall.handleBlockingResponse(
        request: ChatCompletionRequest,
        prompt: String,
        rawMessages: List<PromptFormatter.ChatMessage>,
        completionId: String,
        created: Long
    ) {
        val sb = StringBuilder()
        llmManager.generateFlow(prompt, rawMessages)
            .catch { e -> throw e }
            .collect { token -> sb.append(token) }

        val responseText = sb.toString()
        // Rough token estimate: ~4 chars per token
        val promptTokens = (prompt.length / 4).coerceAtLeast(1)
        val completionTokens = (responseText.length / 4).coerceAtLeast(0)

        val response = ChatCompletionResponse(
            id = completionId,
            created = created,
            model = request.model,
            choices = listOf(
                Choice(
                    index = 0,
                    message = ChatMessage(role = "assistant", content = responseText),
                    finishReason = "stop"
                )
            ),
            usage = Usage(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                totalTokens = promptTokens + completionTokens
            )
        )
        respond(response)
    }

    companion object {
        const val DEFAULT_PORT = 1234
    }
}
