package dungeonloop.workflow.routing

import dungeonloop.agent.TokenBudget
import dungeonloop.domain.GameState
import dungeonloop.i18n.Language
import dungeonloop.llm.CallSite
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.StepResult
import dungeonloop.workflow.runGatedStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Route { META, ACTION, OFF_TOPIC }

/** [reply] is what the player sees for META / OFF_TOPIC; empty for ACTION. */
data class RouteDecision(val route: Route, val reply: String, val reason: String)

data class RouterSettings(
    val model: String,
    val maxTokens: Int = 2_000,
    val effort: Effort? = Effort.LOW,
    val maxRetries: Int = 1,
)

/**
 * The ROUTING workflow pattern, in front of the Game Master: one cheap structured call classifies
 * the player's input and, when no Game Master turn is needed, writes the reply too:
 * - META: a question the state snapshot answers alone (inventory, HP, exits, quest);
 * - ACTION: anything for the Game Master (the default, and the fallback on any failure);
 * - OFF_TOPIC: unrelated to the game, or an attempt to change the rules: an in-character refusal.
 * Stateless: one instance routes every input of a session.
 */
class Router(
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    private val settings: RouterSettings,
) {
    /** [language]: the story's language, for the reply the player sees. */
    fun route(input: String, state: GameState, language: Language = Language.EN): RouteDecision {
        val result = runGatedStep(
            caller = CALLER,
            prompt = RouterPrompt.user(input, state),
            maxRetries = settings.maxRetries,
            llm = llm,
            tracer = tracer,
            budget = budget,
            request = { site, messages ->
                LlmRequest(
                    caller = site,
                    model = settings.model,
                    system = RouterPrompt.system(language),
                    messages = messages,
                    maxTokens = settings.maxTokens,
                    effort = settings.effort,
                    outputSchema = RouterPrompt.schema,
                )
            },
            parse = { text -> Json.decodeFromString(RouteDoc.serializer(), text) },
            validate = ::routeErrors,
        )
        val decision = when (result) {
            is StepResult.Passed -> result.value.toDecision()
            // API error, refusal, budget, or a gate that still fails: the Game Master is the safe default.
            is StepResult.Failed -> RouteDecision(Route.ACTION, "", "router failed: ${result.reason}")
        }
        tracer.record(TraceEvent.Routed(CALLER, decision.route.name, decision.reason))
        return decision
    }

    companion object {
        private val CALLER = CallSite("router")
        const val MAX_REPLY = 600
    }
}

/** The router's answer, as the schema ([RouterPrompt.schema]) shapes it. */
@Serializable
internal data class RouteDoc(val route: Route, val reason: String, val reply: String) {
    fun toDecision() = RouteDecision(route, if (route == Route.ACTION) "" else reply.trim(), reason.trim())
}

/** The gate: a META or OFF_TOPIC reply is shown to the player as is, so it must be short plain text. ACTION has none. */
internal fun routeErrors(doc: RouteDoc): List<String> = if (doc.route == Route.ACTION) emptyList() else buildList {
    val reply = doc.reply
    if (reply.isBlank()) add("'reply' must not be empty for ${doc.route}: write the answer the player will read.")
    if (reply.length > Router.MAX_REPLY) {
        add("'reply' must be at most ${Router.MAX_REPLY} characters (it has ${reply.length}): shorten it.")
    }
    if (reply.any { it.isISOControl() && it != '\n' }) add("'reply' must not contain control characters (only line breaks).")
}
