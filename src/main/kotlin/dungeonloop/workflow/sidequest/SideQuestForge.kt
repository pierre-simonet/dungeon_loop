package dungeonloop.workflow.sidequest

import dungeonloop.adventure.AdventureDoc
import dungeonloop.adventure.DocMapping
import dungeonloop.adventure.GoalDoc
import dungeonloop.adventure.ItemDoc
import dungeonloop.adventure.LocationDoc
import dungeonloop.adventure.NpcDoc
import dungeonloop.adventure.toWorld
import dungeonloop.agent.TokenBudget
import dungeonloop.domain.AreaAddition
import dungeonloop.domain.GameState
import dungeonloop.domain.LocationId
import dungeonloop.domain.RuleResult
import dungeonloop.domain.RuleViolation
import dungeonloop.domain.World
import dungeonloop.domain.WorldLimits
import dungeonloop.domain.addArea
import dungeonloop.i18n.Language
import dungeonloop.llm.CallSite
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.ThinkingDisplay
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.StepResult
import dungeonloop.workflow.forge.forgeJson
import dungeonloop.workflow.forge.promptJson
import dungeonloop.workflow.runGatedStep
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A side quest ready to join the world: [area] passed the domain's dry run against the state it was forged for. */
data class SideQuest(val title: String, val objective: String, val area: AreaAddition)

sealed interface SideQuestOutcome {
    data class Ready(val quest: SideQuest) : SideQuestOutcome

    /** [errors] are the last gate errors, empty when the step failed for another reason. */
    data class Failed(val reason: String, val errors: List<String> = emptyList()) : SideQuestOutcome
}

data class SideQuestSettings(
    val model: String,
    val maxRetries: Int = 2,
    val maxTokens: Int = 16_000,
    val effort: Effort? = Effort.LOW,
    val thinkingDisplay: ThinkingDisplay? = ThinkingDisplay.SUMMARIZED,
)

/** What the idea step returns. */
@Serializable
data class IdeaDoc(val title: String, val hook: String, val objective: String)

/** What the area step returns: the new area, in the adventure file's shapes (items and NPCs say where they are). */
@Serializable
data class AreaDoc(val locations: List<LocationDoc>, val items: List<ItemDoc>, val npcs: List<NpcDoc>)

/**
 * A mini Adventure Forge that the Game Master calls as a tool (spawn_side_quest): an agent calling a workflow.
 * The code fixes the chain, idea -> area, each step behind a gate. The area's gate is a dry run of the very domain
 * rule that will merge it ([addArea]), so the model fixes whatever the game would refuse. Never throws for a model
 * or API error. Stateless: one instance serves a whole session.
 */
class SideQuestForge(
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    private val settings: SideQuestSettings,
) {
    /** [language]: the story's language, so the new area's names and descriptions match the game. */
    fun forge(hint: String, state: GameState, language: Language = Language.EN): SideQuestOutcome {
        val start = System.nanoTime()
        // Nested: it runs inside a Game Master turn, and the meter must keep counting that turn's totals.
        tracer.record(TraceEvent.WorkflowStarted(WORKFLOW, hint, nested = true))
        val outcome = pipeline(hint.trim(), state, language)
        tracer.record(TraceEvent.WorkflowEnded(WORKFLOW, outcome.describe(), elapsedMs(start)))
        return outcome
    }

    private fun pipeline(hint: String, state: GameState, language: Language): SideQuestOutcome {
        // Checks that need no model: each would otherwise cost every attempt of a step that cannot pass.
        if (hint.isEmpty() || hint.length > MAX_HINT || hint.any { it.isISOControl() }) {
            return SideQuestOutcome.Failed("the hint must be 1 to $MAX_HINT printable characters")
        }
        if (state.isOver) return SideQuestOutcome.Failed("the game is over")
        val limits = AreaLimits.of(state.world)
        if (limits.locations.isEmpty() || limits.items.isEmpty()) {
            return SideQuestOutcome.Failed("the world is full: it cannot hold one more location and one more item")
        }

        val idea = timed("idea") { ideaStep(hint, state, language) }.valueOr("idea") { return it }
        val area = timed("area") { areaStep(idea, state, limits, language) }.valueOr("area") { return it }
        val addition = (area.toAddition(state.player.location) as AreaMapping.Mapped).area // the area gate has just mapped it
        return SideQuestOutcome.Ready(SideQuest(idea.title, idea.objective, addition))
    }

    private fun ideaStep(hint: String, state: GameState, language: Language) =
        step("idea", SideQuestSchemas.idea, SideQuestPrompts.idea(hint, state), IdeaDoc.serializer(), language, ::ideaErrors)

    private fun areaStep(idea: IdeaDoc, state: GameState, limits: AreaLimits, language: Language) = step(
        "area", SideQuestSchemas.area,
        SideQuestPrompts.area(promptJson.encodeToString(IdeaDoc.serializer(), idea), state, limits), AreaDoc.serializer(), language,
    ) { area -> areaErrors(area, state, limits) }

    private fun <T> step(
        name: String,
        schema: JsonObject,
        prompt: String,
        serializer: KSerializer<T>,
        language: Language,
        validate: (T) -> List<String>,
    ): StepResult<T> = runGatedStep(
        caller = CallSite("$WORKFLOW.$name"),
        prompt = prompt,
        maxRetries = settings.maxRetries,
        llm = llm,
        tracer = tracer,
        budget = budget,
        request = { site, messages ->
            LlmRequest(
                caller = site,
                model = settings.model,
                system = SideQuestPrompts.system(language),
                messages = messages,
                maxTokens = settings.maxTokens,
                effort = settings.effort,
                thinkingDisplay = settings.thinkingDisplay,
                outputSchema = schema,
            )
        },
        parse = { text -> forgeJson.decodeFromString(serializer, text) },
        validate = validate,
    )

    private inline fun <T> timed(name: String, run: () -> StepResult<T>): StepResult<T> {
        val start = System.nanoTime()
        val result = run()
        val outcome = when (result) {
            is StepResult.Passed -> "ok after ${result.attempts} attempt(s)"
            is StepResult.Failed -> "FAILED after ${result.attempts} attempt(s): ${result.reason}"
        }
        tracer.record(TraceEvent.StepFinished(WORKFLOW, name, outcome, elapsedMs(start)))
        return result
    }

    private fun elapsedMs(start: Long) = (System.nanoTime() - start) / 1_000_000

    companion object {
        const val WORKFLOW = "sidequest"
        const val MAX_HINT = 300
    }
}

// ---- pure functions: limits, gates and mapping ---------------------------------------------------

/** How much a side area may add: at most 3 locations, 3 items and 1 NPC, within what the world can still hold. */
internal data class AreaLimits(val locations: IntRange, val items: IntRange, val npcs: IntRange) {
    companion object {
        fun of(world: World) = AreaLimits(
            locations = 1..minOf(3, WorldLimits.LOCATIONS.last - world.locations.size),
            items = 1..minOf(3, WorldLimits.ITEMS.last - world.items.size),
            npcs = 0..minOf(1, WorldLimits.NPCS.last - world.npcs.size).coerceAtLeast(0),
        )
    }
}

internal sealed interface AreaMapping {
    data class Mapped(val area: AreaAddition) : AreaMapping

    data class Invalid(val errors: List<String>) : AreaMapping
}

private const val MAX_TITLE = 80
private const val MAX_HOOK = 400
private const val MAX_OBJECTIVE = 300
private val FACTS = 2..5

internal fun ideaErrors(idea: IdeaDoc): List<String> =
    textErrors("title", idea.title, MAX_TITLE) + textErrors("hook", idea.hook, MAX_HOOK) + textErrors("objective", idea.objective, MAX_OBJECTIVE)

private fun textErrors(field: String, value: String, max: Int): List<String> = listOfNotNull(
    "'$field' must be 1 to $max characters (it has ${value.length}).".takeIf { value.isBlank() || value.length > max },
    "'$field' must not contain control characters (plain text on one line).".takeIf { value.any { it.isISOControl() } },
)

/** The area gate: the side quest's own bounds, the mapping to the domain, then the domain's dry run. */
internal fun areaErrors(doc: AreaDoc, state: GameState, limits: AreaLimits): List<String> {
    val counts = countErrors(doc, limits)
    return when (val mapping = doc.toAddition(state.player.location)) {
        is AreaMapping.Invalid -> counts + mapping.errors
        is AreaMapping.Mapped -> counts.ifEmpty { dryRunErrors(state, mapping.area) }
    }
}

private fun countErrors(doc: AreaDoc, limits: AreaLimits): List<String> = listOfNotNull(
    "Give 1 to ${limits.locations.last} new locations (there are ${doc.locations.size}).".takeIf { doc.locations.size !in limits.locations },
    "Give 1 to ${limits.items.last} items (there are ${doc.items.size}).".takeIf { doc.items.size !in limits.items },
    "Give at most ${limits.npcs.last} NPC (there are ${doc.npcs.size}).".takeIf { doc.npcs.size !in limits.npcs },
) + doc.npcs.mapIndexedNotNull { index, npc ->
    "NPC #${index + 1} has ${npc.facts.size} facts: give it ${FACTS.first} to ${FACTS.last}.".takeIf { npc.facts.size !in FACTS }
}

/** The rule that will merge the area, run on the same state: pure, so a refusal changes nothing. */
private fun dryRunErrors(state: GameState, area: AreaAddition): List<String> = when (val dryRun = state.addArea(area)) {
    is RuleResult.Ok -> emptyList()
    is RuleResult.Violated -> (dryRun.violation as? RuleViolation.AreaRejected)?.errors ?: listOf(dryRun.violation.message)
}

/**
 * Maps the area step's answer to a domain addition connected to [anchor]. The adventure mapper, run on the new area
 * alone, reports duplicate ids, items or NPCs placed outside the new locations, and item uses missing fields.
 * Malformed ids map through: the dry run reports them (the world validator words them best).
 */
internal fun AreaDoc.toAddition(anchor: LocationId): AreaMapping =
    when (val mapped = AdventureDoc("", "", anchor.value, GoalDoc("", "", ""), locations, items, npcs).toWorld()) {
        is DocMapping.Invalid -> AreaMapping.Invalid(mapped.errors)
        is DocMapping.Mapped -> mapped.world.let { area ->
            AreaMapping.Mapped(AreaAddition(anchor, area.locations.values.toList(), area.items.values.toList(), area.npcs.values.toList()))
        }
    }

private inline fun <T> StepResult<T>.valueOr(step: String, onFailure: (SideQuestOutcome.Failed) -> Nothing): T = when (this) {
    is StepResult.Passed -> value
    is StepResult.Failed -> onFailure(SideQuestOutcome.Failed("the $step step failed: $reason", errors))
}

private fun SideQuestOutcome.describe(): String = when (this) {
    is SideQuestOutcome.Ready -> "ready: '${quest.title}', ${quest.area.locations.size} new location(s) from ${quest.area.anchor}"
    is SideQuestOutcome.Failed -> "FAILED: $reason"
}
