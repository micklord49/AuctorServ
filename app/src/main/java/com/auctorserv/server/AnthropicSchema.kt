package com.auctorserv.server

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

// ── Request types ──────────────────────────────────────────────────────────────

/**
 * An Anthropic message. [content] is either a plain JSON string or an array
 * of content-block objects (e.g. `[{"type":"text","text":"..."}]`).
 */
@Serializable
data class AnthropicMessage(
    val role: String,
    val content: JsonElement
)

@Serializable
data class AnthropicMessagesRequest(
    val model: String,
    val messages: List<AnthropicMessage>,
    @SerialName("max_tokens") val maxTokens: Int = 1024,
    /** Optional system prompt (top-level field, not part of messages). */
    val system: String? = null,
    val stream: Boolean = false,
    val temperature: Float? = null,
    @SerialName("top_p") val topP: Float? = null,
    @SerialName("stop_sequences") val stopSequences: List<String>? = null,
    val metadata: AnthropicMetadata? = null
)

@Serializable
data class AnthropicMetadata(
    @SerialName("user_id") val userId: String? = null
)

// ── Non-streaming response types ───────────────────────────────────────────────

@Serializable
data class AnthropicTextBlock(
    val type: String = "text",
    val text: String
)

@Serializable
data class AnthropicUsage(
    @SerialName("input_tokens") val inputTokens: Int,
    @SerialName("output_tokens") val outputTokens: Int
)

@Serializable
data class AnthropicMessagesResponse(
    val id: String,
    val type: String = "message",
    val role: String = "assistant",
    val content: List<AnthropicTextBlock>,
    val model: String,
    @SerialName("stop_reason") val stopReason: String = "end_turn",
    @SerialName("stop_sequence") val stopSequence: String? = null,
    val usage: AnthropicUsage
)

// ── Streaming event types ──────────────────────────────────────────────────────

@Serializable
data class AnthropicStreamMessage(
    val id: String,
    val type: String = "message",
    val role: String = "assistant",
    val content: List<AnthropicTextBlock> = emptyList(),
    val model: String,
    @SerialName("stop_reason") val stopReason: String? = null,
    @SerialName("stop_sequence") val stopSequence: String? = null,
    val usage: AnthropicUsage
)

@Serializable
data class AnthropicMessageStartEvent(
    val type: String = "message_start",
    val message: AnthropicStreamMessage
)

@Serializable
data class AnthropicContentBlockObj(
    val type: String = "text",
    val text: String = ""
)

@Serializable
data class AnthropicContentBlockStartEvent(
    val type: String = "content_block_start",
    val index: Int = 0,
    @SerialName("content_block") val contentBlock: AnthropicContentBlockObj
)

@Serializable
data class AnthropicTextDelta(
    val type: String = "text_delta",
    val text: String
)

@Serializable
data class AnthropicContentBlockDeltaEvent(
    val type: String = "content_block_delta",
    val index: Int = 0,
    val delta: AnthropicTextDelta
)

@Serializable
data class AnthropicContentBlockStopEvent(
    val type: String = "content_block_stop",
    val index: Int = 0
)

@Serializable
data class AnthropicStopDelta(
    @SerialName("stop_reason") val stopReason: String = "end_turn",
    @SerialName("stop_sequence") val stopSequence: String? = null
)

@Serializable
data class AnthropicDeltaUsage(
    @SerialName("output_tokens") val outputTokens: Int
)

@Serializable
data class AnthropicMessageDeltaEvent(
    val type: String = "message_delta",
    val delta: AnthropicStopDelta,
    val usage: AnthropicDeltaUsage
)

@Serializable
data class AnthropicMessageStopEvent(
    val type: String = "message_stop"
)

@Serializable
data class AnthropicPingEvent(
    val type: String = "ping"
)

// ── Helpers ────────────────────────────────────────────────────────────────────

/**
 * Extracts a plain string from an Anthropic message content field, which may
 * be either a JSON string primitive or an array of content-block objects.
 */
internal fun JsonElement.anthropicContentText(): String = when (this) {
    is JsonPrimitive -> contentOrNull ?: ""
    is JsonArray -> this.mapNotNull { elem ->
        (elem as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
    }.joinToString("\n")
    else -> ""
}
