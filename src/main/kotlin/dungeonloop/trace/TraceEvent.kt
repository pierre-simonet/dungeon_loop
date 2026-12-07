package dungeonloop.trace

import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface TraceEvent {

    @Serializable
    @SerialName("session_started")
    data class SessionStarted(val world: String, val models: Map<String, String>) : TraceEvent

    @Serializable
    @SerialName("turn_started")
    data class TurnStarted(val turn: Int, val input: String) : TraceEvent

    /** One LLM round trip: the full request (to see the context grow) and the full response. */
    @Serializable
    @SerialName("llm_call")
    data class LlmCallCompleted(
        val caller: CallSite,
        val request: LlmRequest,
        val response: LlmResponse,
        val latencyMs: Long,
        /** null when the model has no configured price. */
        val costUsd: Double?,
    ) : TraceEvent

    @Serializable
    @SerialName("llm_call_failed")
    data class LlmCallFailed(val caller: CallSite, val model: String, val error: String, val latencyMs: Long) : TraceEvent

    @Serializable
    @SerialName("tool_executed")
    data class ToolExecuted(
        val caller: CallSite,
        val toolUse: ContentBlock.ToolUse,
        val result: ContentBlock.ToolResult,
    ) : TraceEvent

    /** A domain state change that actually happened (from a GameEvent). */
    @Serializable
    @SerialName("state_changed")
    data class StateChanged(val kind: String, val detail: String) : TraceEvent

    @Serializable
    @SerialName("loop_aborted")
    data class LoopAborted(val caller: CallSite, val reason: String) : TraceEvent

    @Serializable
    @SerialName("turn_ended")
    data class TurnEnded(val turn: Int, val outcome: String) : TraceEvent
}
