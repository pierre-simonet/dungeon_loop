package dungeonloop.workflow.lawyer

import dungeonloop.agent.TokenBudget
import dungeonloop.domain.GameEvent
import dungeonloop.domain.GameState
import dungeonloop.llm.CallSite
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.trace.Tracer
import dungeonloop.workflow.StepResult
import dungeonloop.workflow.runGatedStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Empty [issues] = the narration matches the state changes. */
data class Verdict(val issues: List<String>) {
    val consistent: Boolean get() = issues.isEmpty()
}

data class LawyerSettings(
    val model: String,
    val maxTokens: Int = 4_000,
    val effort: Effort? = Effort.LOW,
    val maxRetries: Int = 1,
)

/**
 * The rules lawyer is an EVALUATOR on an engine's output. After a Game Master turn, one cheap
 * structured call compares the narration with the GameEvents that actually happened and with the
 * state after the turn. The model only spots mismatches: the caller decides what to do with the
 * verdict (send [critique] back to the engine once) and records it in the trace. Stateless.
 */
class RulesLawyer(
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    private val settings: LawyerSettings,
) {
    /**
     * [changes] = the GameEvents applied during the turn (possibly empty), [state] = the state after it.
     * Returns null when the check itself failed: no verdict, the caller carries on.
     */
    fun check(input: String, narration: String, changes: List<GameEvent>, state: GameState): Verdict? {
        val result = runGatedStep(
            caller = CallSite(COMPONENT),
            prompt = LawyerPrompt.check(input, narration, changes, state),
            maxRetries = settings.maxRetries,
            llm = llm,
            tracer = tracer,
            budget = budget,
            request = { site, messages ->
                LlmRequest(
                    caller = site,
                    model = settings.model,
                    system = LawyerPrompt.SYSTEM,
                    messages = messages,
                    maxTokens = settings.maxTokens,
                    effort = settings.effort,
                    outputSchema = VERDICT_SCHEMA,
                )
            },
            parse = { text -> Json.decodeFromString(VerdictDoc.serializer(), text) },
            validate = ::verdictErrors,
        )
        // API errors, refusals, max_tokens, an exhausted budget or a gate that still fails: no verdict.
        return when (result) {
            is StepResult.Passed -> Verdict(result.value.issues)
            is StepResult.Failed -> null
        }
    }

    /** The message sent back to the engine. Starts with "[Rules lawyer]", which the Game Master's prompt explains. */
    fun critique(verdict: Verdict): String {
        require(!verdict.consistent) { "a consistent verdict has nothing to critique" }
        return "[Rules lawyer] Your last narration does not match the game state:\n" +
            verdict.issues.joinToString("\n") { "- $it" } + "\n" +
            "Fix it now: call the tools if a change should really happen, otherwise retell what actually happened. " +
            "Answer with the corrected narration only."
    }

    companion object {
        const val COMPONENT = "lawyer"
    }
}

/** The model's answer. The schema guarantees the shape, [verdictErrors] checks the rest. */
@Serializable
internal data class VerdictDoc(val consistent: Boolean, val issues: List<String>)

/** Structured output: additionalProperties:false and no length bounds (the gate checks them). */
internal val VERDICT_SCHEMA: JsonObject = Json.parseToJsonElement(
    """{"type":"object","additionalProperties":false,"required":["consistent","issues"],
        "properties":{"consistent":{"type":"boolean"},"issues":{"type":"array","items":{"type":"string"}}}}""",
).jsonObject

private const val MAX_ISSUES = 5
private const val MAX_ISSUE_LENGTH = 300

/**
 * The gate. An issue must be one line: it goes into the critique as a bullet, and a newline could
 * start a line the engine would read as coming from the game.
 */
internal fun verdictErrors(doc: VerdictDoc): List<String> = buildList {
    val count = doc.issues.size
    if (doc.consistent && count > 0) {
        add("'consistent' is true, so 'issues' must be empty (it has $count). If something is wrong, set 'consistent' to false.")
    }
    if (!doc.consistent && count == 0) {
        add("'consistent' is false, so 'issues' must list 1 to $MAX_ISSUES problems (it is empty). If nothing is wrong, set 'consistent' to true.")
    }
    if (count > MAX_ISSUES) add("'issues' must have at most $MAX_ISSUES entries (it has $count): keep the most important ones.")
    doc.issues.forEachIndexed { index, issue ->
        if (issue.isBlank() || issue.length > MAX_ISSUE_LENGTH) {
            add("Issue ${index + 1} must be 1 to $MAX_ISSUE_LENGTH characters (it has ${issue.length}).")
        }
        if (issue.any { it.isISOControl() }) add("Issue ${index + 1} must be a single line, without control characters.")
    }
}
