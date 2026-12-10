package dungeonloop.llm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/*
 * Our own small vocabulary for talking to an LLM. It mirrors the Messages API shapes 1:1
 * (and serializes to the same JSON), but nothing outside AnthropicLlmClient depends on the SDK.
 */

@Serializable
enum class Role {
    @SerialName("user") USER,
    @SerialName("assistant") ASSISTANT,
}

@Serializable
sealed interface ContentBlock {

    @Serializable
    @SerialName("text")
    data class Text(val text: String) : ContentBlock

    /** The model asks us to run a tool. `input` is untrusted JSON: validate before use. */
    @Serializable
    @SerialName("tool_use")
    data class ToolUse(val id: String, val name: String, val input: JsonObject) : ContentBlock

    @Serializable
    @SerialName("tool_result")
    data class ToolResult(
        @SerialName("tool_use_id") val toolUseId: String,
        val content: String,
        @SerialName("is_error") val isError: Boolean = false,
    ) : ContentBlock

    /**
     * The model's reasoning (a summary, or empty when display is "omitted"). Opaque to us:
     * it must be sent back unchanged, signature included, or the API rejects the history.
     */
    @Serializable
    @SerialName("thinking")
    data class Thinking(val thinking: String, val signature: String) : ContentBlock

    @Serializable
    @SerialName("redacted_thinking")
    data class RedactedThinking(val data: String) : ContentBlock
}

@Serializable
data class Message(val role: Role, val content: List<ContentBlock>) {
    companion object {
        fun user(text: String) = Message(Role.USER, listOf(ContentBlock.Text(text)))
        fun user(blocks: List<ContentBlock>) = Message(Role.USER, blocks)
        fun assistant(blocks: List<ContentBlock>) = Message(Role.ASSISTANT, blocks)
    }
}

/** A tool definition as sent to the model: name, description and an explicit JSON Schema. */
@Serializable
data class ToolSpec(
    val name: String,
    val description: String,
    @SerialName("input_schema") val inputSchema: JsonObject,
)

/**
 * Who is making a call (for the trace). Never sent to the API.
 * @param detail what this call is about when a component makes several at once (e.g. which NPC).
 */
@Serializable
data class CallSite(val component: String, val iteration: Int? = null, val detail: String? = null)

@Serializable
enum class Effort { LOW, MEDIUM, HIGH, XHIGH, MAX }

@Serializable
enum class ThinkingDisplay { SUMMARIZED, OMITTED }

@Serializable
data class LlmRequest(
    val caller: CallSite,
    val model: String,
    val system: String,
    val messages: List<Message>,
    val tools: List<ToolSpec> = emptyList(),
    val maxTokens: Int,
    /** null = the model's default effort. */
    val effort: Effort? = null,
    /** null = don't send a thinking config (the model's default applies). */
    val thinkingDisplay: ThinkingDisplay? = null,
    /** A JSON Schema the answer must follow (structured outputs); null = free text. */
    val outputSchema: JsonObject? = null,
)

@Serializable
sealed interface StopReason {
    @Serializable @SerialName("end_turn") data object EndTurn : StopReason
    @Serializable @SerialName("tool_use") data object ToolUse : StopReason
    @Serializable @SerialName("max_tokens") data object MaxTokens : StopReason

    @Serializable
    @SerialName("refusal")
    data class Refusal(val category: String? = null, val explanation: String? = null) : StopReason

    /** Anything else (stop_sequence, pause_turn, model_context_window_exceeded, ...), kept raw. */
    @Serializable
    @SerialName("other")
    data class Other(val raw: String) : StopReason
}

@Serializable
data class Usage(
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheCreationInputTokens: Long = 0,
    val cacheReadInputTokens: Long = 0,
) {
    /** Everything the model read: uncached input + cache writes + cache reads. */
    val totalInputTokens: Long get() = inputTokens + cacheCreationInputTokens + cacheReadInputTokens
    val totalTokens: Long get() = totalInputTokens + outputTokens

    operator fun plus(other: Usage) = Usage(
        inputTokens + other.inputTokens,
        outputTokens + other.outputTokens,
        cacheCreationInputTokens + other.cacheCreationInputTokens,
        cacheReadInputTokens + other.cacheReadInputTokens,
    )

    companion object {
        val ZERO = Usage(0, 0)
    }
}

@Serializable
data class LlmResponse(
    val id: String,
    /** The model that actually answered (used for pricing). */
    val model: String,
    val content: List<ContentBlock>,
    val stopReason: StopReason,
    val usage: Usage,
) {
    val text: String get() = content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
    val toolUses: List<ContentBlock.ToolUse> get() = content.filterIsInstance<ContentBlock.ToolUse>()
}
