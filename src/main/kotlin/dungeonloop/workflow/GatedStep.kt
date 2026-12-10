package dungeonloop.workflow

import dungeonloop.agent.TokenBudget
import dungeonloop.llm.CallSite
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.Message
import dungeonloop.llm.StopReason
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer

/** The result of one gated step: the validated value, or why the step gave up. */
sealed interface StepResult<out T> {
    val attempts: Int

    data class Passed<T>(val value: T, override val attempts: Int) : StepResult<T>

    /** [errors] are the last gate errors, empty when the step failed for another reason. */
    data class Failed(val reason: String, val errors: List<String>, override val attempts: Int) : StepResult<Nothing>
}

/**
 * One workflow step behind a programmatic gate: call the model, parse its JSON, validate it in
 * plain Kotlin. On failure, the model's answer and the gate's errors are APPENDED to the step's
 * conversation and the step is retried, at most [maxRetries] times. The code decides everything
 * here: how many attempts, what counts as valid, what the model is told.
 *
 * Appending (instead of rebuilding the prompt) keeps thinking blocks valid and lets a retry
 * read the first attempt's prompt from the cache.
 */
fun <T> runGatedStep(
    caller: CallSite,
    prompt: String,
    maxRetries: Int,
    llm: LlmClient,
    tracer: Tracer,
    budget: TokenBudget,
    request: (CallSite, List<Message>) -> LlmRequest,
    parse: (String) -> T,
    validate: (T) -> List<String>,
): StepResult<T> {
    var messages = listOf(Message.user(prompt))
    var attempt = 0
    while (true) {
        attempt++
        if (budget.isExhausted()) {
            return StepResult.Failed("session token budget exhausted (${budget.usedTokens()} of ${budget.limit} tokens)", emptyList(), attempt - 1)
        }
        val site = caller.copy(iteration = attempt)
        val response = try {
            llm.complete(request(site, messages))
        } catch (e: LlmException) {
            return StepResult.Failed("LLM call failed: ${e.message}", emptyList(), attempt)
        }
        if (response.stopReason != StopReason.EndTurn) {
            // max_tokens = truncated JSON, refusal = no answer: retrying the same request will not help.
            return StepResult.Failed("the model stopped with ${response.stopReason.describe()}", emptyList(), attempt)
        }
        val parsed = parseOrErrors(response.text, parse)
        val errors = parsed.second ?: validate(parsed.first!!)
        tracer.record(TraceEvent.GateChecked(site, errors))
        if (errors.isEmpty()) return StepResult.Passed(parsed.first!!, attempt)
        if (attempt > maxRetries) return StepResult.Failed("the gate still fails after $attempt attempt(s)", errors, attempt)
        messages = messages + Message.assistant(response.content) + Message.user(retryPrompt(errors))
    }
}

private fun <T> parseOrErrors(text: String, parse: (String) -> T): Pair<T?, List<String>?> = try {
    parse(text) to null
} catch (e: IllegalArgumentException) { // kotlinx SerializationException is an IllegalArgumentException
    null to listOf("Your answer is not valid JSON for the requested schema: ${e.message?.take(300)}")
}

internal fun retryPrompt(errors: List<String>): String =
    "Your JSON failed validation. Fix every problem below and return the complete corrected JSON (not a diff):\n" +
        errors.joinToString("\n") { "- $it" }

private fun StopReason.describe(): String = when (this) {
    StopReason.EndTurn -> "end_turn"
    StopReason.ToolUse -> "tool_use"
    StopReason.MaxTokens -> "max_tokens (the JSON was cut off: raise this step's max-tokens setting)"
    is StopReason.Refusal -> "a refusal${category?.let { " ($it)" }.orEmpty()}"
    is StopReason.Other -> raw
}
