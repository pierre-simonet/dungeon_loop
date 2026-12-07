package dungeonloop.agent

import dungeonloop.llm.Effort
import dungeonloop.llm.ThinkingDisplay

/** Everything that defines an agent: who it is, which model, which tools, which limits. */
data class AgentSpec(
    val name: String,
    val model: String,
    val systemPrompt: String,
    val tools: ToolRegistry,
    /** Max LLM calls per turn. */
    val maxIterations: Int = 8,
    /** Max output tokens per LLM call. */
    val maxTokens: Int = 16_000,
    val effort: Effort? = null,
    val thinkingDisplay: ThinkingDisplay? = null,
)

/** Session-wide token guardrail. [used] reads the running total (the UsageMeter, in the app). */
class TokenBudget(val limit: Long, private val used: () -> Long) {
    fun usedTokens(): Long = used()
    fun isExhausted(): Boolean = used() >= limit

    companion object {
        val UNLIMITED = TokenBudget(Long.MAX_VALUE) { 0 }
    }
}

sealed interface AbortReason {
    val description: String

    data class IterationCap(val max: Int) : AbortReason {
        override val description get() = "iteration cap of $max LLM calls per turn reached"
    }

    data class TokenBudgetExhausted(val used: Long, val limit: Long) : AbortReason {
        override val description get() = "session token budget exhausted ($used / $limit tokens)"
    }

    data object MaxTokens : AbortReason {
        override val description get() = "the response was cut off by max_tokens"
    }

    data class Refusal(val category: String?) : AbortReason {
        override val description get() = "the model refused (category: ${category ?: "unknown"})"
    }

    data class UnexpectedStop(val stopReason: String) : AbortReason {
        override val description get() = "unexpected stop reason '$stopReason'"
    }

    data class LlmFailure(val message: String) : AbortReason {
        override val description get() = "LLM call failed: $message"
    }
}

sealed interface TurnOutcome {
    /** LLM calls made (or attempted) during the turn. */
    val iterations: Int

    data class Completed(val narration: String, override val iterations: Int) : TurnOutcome
    data class Aborted(val reason: AbortReason, val partialText: String, override val iterations: Int) : TurnOutcome
}
