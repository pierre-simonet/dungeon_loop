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

    /** A code-driven workflow (e.g. the adventure forge) begins; the meter's `turn` totals restart here. */
    @Serializable
    @SerialName("workflow_started")
    data class WorkflowStarted(
        val workflow: String,
        val input: String,
        /** Run inside a player turn (e.g. a GM tool): the meter keeps that turn's totals running. */
        val nested: Boolean = false,
    ) : TraceEvent

    /** A deterministic check of an LLM answer. `errors` is empty when it passed. */
    @Serializable
    @SerialName("gate_checked")
    data class GateChecked(val caller: CallSite, val errors: List<String>) : TraceEvent

    /** An LLM critic's verdict: per-criterion scores, their overall, and the score needed to pass. */
    @Serializable
    @SerialName("critic_scored")
    data class CriticScored(
        val caller: CallSite,
        val scores: Map<String, Int>,
        val overall: Double,
        val passScore: Double,
    ) : TraceEvent

    /** `outcome` is free-form text from the workflow (e.g. "ok after 2 attempt(s)"). */
    @Serializable
    @SerialName("step_finished")
    data class StepFinished(val workflow: String, val step: String, val outcome: String, val wallMs: Long) : TraceEvent

    @Serializable
    @SerialName("workflow_ended")
    data class WorkflowEnded(val workflow: String, val outcome: String, val wallMs: Long) : TraceEvent

    /** The router's decision for one player input: META, ACTION or OFF_TOPIC (Phase 3). */
    @Serializable
    @SerialName("routed")
    data class Routed(val caller: CallSite, val route: String, val reason: String) : TraceEvent

    /**
     * The rules lawyer's verdict on a turn's narration. `issues` is empty when the narration matches
     * the state changes; `correcting` = the critique is sent back to the engine (false = audit only).
     */
    @Serializable
    @SerialName("lawyer_checked")
    data class LawyerChecked(val caller: CallSite, val issues: List<String>, val correcting: Boolean) : TraceEvent

    /** An action proposed by an LLM and refused by the domain: the workflow engine's equivalent of a tool error. */
    @Serializable
    @SerialName("action_rejected")
    data class ActionRejected(val caller: CallSite, val action: String, val reason: String) : TraceEvent
}
