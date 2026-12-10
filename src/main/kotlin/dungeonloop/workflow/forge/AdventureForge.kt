package dungeonloop.workflow.forge

import dungeonloop.adventure.AdventureDoc
import dungeonloop.adventure.DocMapping
import dungeonloop.adventure.GoalDoc
import dungeonloop.adventure.NpcDoc
import dungeonloop.adventure.toWorld
import dungeonloop.agent.TokenBudget
import dungeonloop.domain.Npc
import dungeonloop.domain.NpcId
import dungeonloop.domain.World
import dungeonloop.domain.WorldDefect
import dungeonloop.domain.validateMap
import dungeonloop.domain.validateNpcDetails
import dungeonloop.domain.validatePlayable
import dungeonloop.domain.validateWorld
import dungeonloop.i18n.Language
import dungeonloop.llm.CallSite
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.ThinkingDisplay
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.StepResult
import dungeonloop.workflow.runGatedStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import java.util.Locale

data class ForgeSettings(
    /** Premise, map, placement and fixer: the steps that write the adventure. */
    val writerModel: String,
    val criticModel: String,
    val personaModel: String,
    val maxRetries: Int = 2,
    val maxFixRounds: Int = 2,
    val passScore: Double = 7.0,
    val maxTokens: Int = 16_000,
    val effort: Effort? = Effort.LOW,
    val thinkingDisplay: ThinkingDisplay? = ThinkingDisplay.SUMMARIZED,
)

data class CriticRound(val round: Int, val critic: CriticDoc)

sealed interface ForgeOutcome {
    /** [passed] = the critic accepted it; otherwise the best-scoring valid version is kept. */
    data class Forged(val world: World, val doc: AdventureDoc, val rounds: List<CriticRound>, val passed: Boolean) : ForgeOutcome

    data class Failed(val step: String, val reason: String, val errors: List<String> = emptyList()) : ForgeOutcome
}

/**
 * The Adventure Forge is a WORKFLOW: the code fixes the sequence of LLM calls, the model only
 * fills in each step. Patterns, in order:
 * 1. prompt chaining: premise -> map -> placement, each output feeding the next prompt;
 * 2. gates: plain Kotlin (the domain rules) validates every output, with retries on failure;
 * 3. parallelization (sectioning): one persona call per NPC, run concurrently;
 * 4. evaluator-optimizer: a critic scores the adventure, a fixer revises it, for bounded rounds.
 * Stateless: one instance can forge several adventures.
 */
class AdventureForge(
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    private val settings: ForgeSettings,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /** [language]: the adventure is written in it (names, descriptions, personas); ids stay ASCII. */
    fun forge(theme: String, language: Language = Language.EN): ForgeOutcome {
        val start = nanoTime()
        tracer.record(TraceEvent.WorkflowStarted(WORKFLOW, theme))
        val outcome = when (val result = pipeline(theme.trim(), language)) {
            is ForgeOutcome.Forged -> result.copy(doc = result.doc.copy(language = language.code))
            is ForgeOutcome.Failed -> result
        }
        tracer.record(TraceEvent.WorkflowEnded(WORKFLOW, outcome.describe(), elapsedMs(start)))
        return outcome
    }

    private fun pipeline(theme: String, language: Language): ForgeOutcome {
        if (theme.isEmpty() || theme.length > MAX_THEME || theme.any { it.isISOControl() }) {
            return ForgeOutcome.Failed("input", "the theme must be 1 to $MAX_THEME printable characters")
        }
        // 1. Prompt chaining, each step behind its gate. A failed step ends the workflow, clearly.
        val premise = timed("premise") { premiseStep(theme, language) }.valueOr("premise") { return it }
        val map = timed("map") { mapStep(premise, language) }.valueOr("map") { return it }
        val placement = timed("placement") { placementStep(premise, map, language) }.valueOr("placement") { return it }
        // 2. Parallelization: one persona per NPC, concurrently.
        val adventure = personas(assemble(premise, map, placement), language).valueOr("personas") { return it }
        // 3. Evaluator-optimizer.
        return criticLoop(adventure, language)
    }

    // ---- the steps ---------------------------------------------------------------------------

    private fun premiseStep(theme: String, language: Language) = step(
        CallSite("$WORKFLOW.premise"), settings.writerModel, ForgePrompts.premiseSystem(language), ForgeSchemas.premise,
        ForgePrompts.premise(theme), PremiseDoc.serializer(), ::premiseErrors,
    )

    private fun mapStep(premise: PremiseDoc, language: Language) = step(
        CallSite("$WORKFLOW.map"), settings.writerModel, ForgePrompts.designerSystem(language), ForgeSchemas.map,
        ForgePrompts.map(premise.toPromptJson()), MapDoc.serializer(),
    ) { map -> mapErrors(premise, map) }

    private fun placementStep(premise: PremiseDoc, map: MapDoc, language: Language) = step(
        CallSite("$WORKFLOW.placement"), settings.writerModel, ForgePrompts.designerSystem(language), ForgeSchemas.placement,
        ForgePrompts.placement(premise.toPromptJson(), promptJson.encodeToString(MapDoc.serializer(), map)), PlacementDoc.serializer(),
    ) { placement -> worldErrors(assemble(premise, map, placement), ::validateWorld) }

    private fun personaStep(draft: AdventureDoc, draftWorld: World, npc: NpcDoc, language: Language) = step(
        CallSite("$WORKFLOW.persona", detail = npc.id), settings.personaModel, ForgePrompts.personaSystem(language), ForgeSchemas.persona,
        ForgePrompts.persona(ForgePrompts.summary(draft), npc.name, npc.id, role = npc.persona, location = npc.location),
        PersonaDoc.serializer(),
    ) { persona ->
        // The domain rule, applied to a world holding just this NPC with its new details.
        val id = NpcId(npc.id)
        validateNpcDetails(draftWorld.copy(npcs = mapOf(id to Npc(id, npc.name, persona.persona, persona.facts)))).map { it.message }
    }

    private fun criticStep(adventure: AdventureDoc, round: Int) = step(
        CallSite("$WORKFLOW.critic", detail = "round $round"), settings.criticModel, ForgePrompts.criticSystem, ForgeSchemas.critic,
        ForgePrompts.critic(adventure.toPromptJson()), CriticDoc.serializer(),
    ) { critic -> critic.scores.filterValues { it !in 1..10 }.map { (name, score) -> "'$name' must be an integer from 1 to 10, not $score." } }

    private fun fixerStep(adventure: AdventureDoc, critic: CriticDoc, round: Int, language: Language): StepResult<AdventureDoc> {
        val feedback = critic.feedback.take(MAX_FEEDBACK).ifEmpty {
            listOf("Raise the lowest scores: coherence ${critic.coherence}, fun ${critic.enjoyment}, solvability ${critic.solvability}.")
        }
        return step(
            CallSite("$WORKFLOW.fixer", detail = "round $round"), settings.writerModel, ForgePrompts.designerSystem(language), ForgeSchemas.adventure,
            ForgePrompts.fixer(adventure.toPromptJson(), feedback), AdventureDoc.serializer(),
        ) { fixed -> worldErrors(fixed, ::validatePlayable) } // the fixer may add NPCs: they need personas too
    }

    // ---- parallelization ---------------------------------------------------------------------

    /** One persona step per NPC, all at once. Any failure fails the whole step (SDK retries already cover blips). */
    private fun personas(draft: AdventureDoc, language: Language): StepResult<AdventureDoc> {
        if (draft.npcs.isEmpty()) return StepResult.Passed(draft, 0)
        val draftWorld = (draft.toWorld() as DocMapping.Mapped).world // the placement gate has just accepted it
        val start = nanoTime()
        val results = runBlocking {
            draft.npcs.map { npc ->
                async(Dispatchers.IO) {
                    val stepStart = nanoTime()
                    Triple(npc, personaStep(draft, draftWorld, npc, language), elapsedMs(stepStart))
                }
            }.awaitAll()
        }
        val wall = elapsedMs(start)
        val timing = "${results.size} in parallel: wall ${seconds(wall)}, sum of the persona steps ${seconds(results.sumOf { it.third })}"
        val failed = results.firstOrNull { it.second is StepResult.Failed }
        if (failed != null) {
            val (npc, result, _) = failed
            result as StepResult.Failed
            tracer.record(TraceEvent.StepFinished(WORKFLOW, "personas", "FAILED for ${npc.id}: ${result.reason} ($timing)", wall))
            return StepResult.Failed("persona of '${npc.id}': ${result.reason}", result.errors, results.size)
        }
        tracer.record(TraceEvent.StepFinished(WORKFLOW, "personas", "ok, $timing", wall))
        val personas = results.associate { (npc, result, _) -> npc.id to (result as StepResult.Passed).value }
        return StepResult.Passed(
            draft.copy(npcs = draft.npcs.map { npc -> personas.getValue(npc.id).let { npc.copy(persona = it.persona, facts = it.facts) } }),
            results.size,
        )
    }

    // ---- evaluator-optimizer -----------------------------------------------------------------

    private fun criticLoop(first: AdventureDoc, language: Language): ForgeOutcome {
        var current = first
        var best: Pair<AdventureDoc, Double>? = null
        val rounds = mutableListOf<CriticRound>()
        for (round in 1..settings.maxFixRounds + 1) {
            val critic = when (val result = timed("critic round $round") { criticStep(current, round) }) {
                is StepResult.Passed -> result.value
                is StepResult.Failed -> break // keep the best version scored so far, or the current one
            }
            rounds += CriticRound(round, critic)
            tracer.record(TraceEvent.CriticScored(CallSite("$WORKFLOW.critic", detail = "round $round"), critic.scores, critic.overall, settings.passScore))
            if (best == null || critic.overall > best.second) best = current to critic.overall
            if (critic.overall >= settings.passScore) return finish(current, rounds, passed = true)
            if (round > settings.maxFixRounds) break
            current = when (val fixed = timed("fixer round $round") { fixerStep(current, critic, round, language) }) {
                is StepResult.Passed -> fixed.value
                is StepResult.Failed -> break
            }
        }
        return finish(best?.first ?: current, rounds, passed = false)
    }

    /** A last check on the version we keep: it must map to a world and pass every rule. */
    private fun finish(doc: AdventureDoc, rounds: List<CriticRound>, passed: Boolean): ForgeOutcome =
        when (val mapped = doc.toWorld()) {
            is DocMapping.Invalid -> ForgeOutcome.Failed("final check", "the adventure does not map to a world", mapped.errors)
            is DocMapping.Mapped -> {
                val defects = validatePlayable(mapped.world)
                if (defects.isEmpty()) {
                    ForgeOutcome.Forged(mapped.world, doc, rounds.toList(), passed)
                } else {
                    ForgeOutcome.Failed("final check", "the adventure is not playable", defects.map { it.message })
                }
            }
        }

    // ---- helpers -----------------------------------------------------------------------------

    private fun <T> step(
        caller: CallSite,
        model: String,
        system: String,
        schema: JsonObject,
        prompt: String,
        serializer: KSerializer<T>,
        validate: (T) -> List<String>,
    ): StepResult<T> = runGatedStep(
        caller = caller,
        prompt = prompt,
        maxRetries = settings.maxRetries,
        llm = llm,
        tracer = tracer,
        budget = budget,
        request = { site, messages ->
            LlmRequest(
                caller = site,
                model = model,
                system = system,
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
        val start = nanoTime()
        val result = run()
        val outcome = when (result) {
            is StepResult.Passed -> "ok after ${result.attempts} attempt(s)"
            is StepResult.Failed -> "FAILED after ${result.attempts} attempt(s): ${result.reason}"
        }
        tracer.record(TraceEvent.StepFinished(WORKFLOW, name, outcome, elapsedMs(start)))
        return result
    }

    private fun elapsedMs(start: Long) = (nanoTime() - start) / 1_000_000

    companion object {
        const val WORKFLOW = "forge"
        const val MAX_THEME = 80
        private const val MAX_FEEDBACK = 5
    }
}

// ---- pure functions: assembly and gates (unit-tested) -----------------------------------------

private inline fun <T> StepResult<T>.valueOr(step: String, onFailure: (ForgeOutcome.Failed) -> Nothing): T = when (this) {
    is StepResult.Passed -> value
    is StepResult.Failed -> onFailure(ForgeOutcome.Failed(step, reason, errors))
}

internal fun assemble(premise: PremiseDoc, map: MapDoc, placement: PlacementDoc) = AdventureDoc(
    title = premise.title,
    intro = premise.intro,
    start = map.start,
    goal = placement.goal,
    locations = map.locations,
    items = placement.items,
    // Until the persona step runs, an NPC's persona is its one-line role.
    npcs = placement.npcs.map { NpcDoc(it.id, it.name, it.location, persona = it.role, facts = emptyList()) },
)

internal fun premiseErrors(premise: PremiseDoc): List<String> = buildList {
    fun check(field: String, value: String, max: Int) {
        if (value.isBlank() || value.length > max) add("'$field' must be 1 to $max characters (it has ${value.length}).")
        if (value.any { it.isISOControl() && it != '\n' }) add("'$field' must not contain control characters.")
    }
    check("title", premise.title, 80)
    check("setting", premise.setting, 400)
    check("tone", premise.tone, 100)
    check("intro", premise.intro, 1200)
    check("quest", premise.quest, 300)
}

/** The map gate: the mapper's structural checks, then the domain's map rules. */
internal fun mapErrors(premise: PremiseDoc, map: MapDoc): List<String> {
    val mapOnly = AdventureDoc(premise.title, premise.intro, map.start, GoalDoc("", "", ""), map.locations, emptyList(), emptyList())
    return when (val mapped = mapOnly.toWorld()) {
        is DocMapping.Invalid -> mapped.errors
        is DocMapping.Mapped -> validateMap(mapped.world.start, mapped.world.locations).map { it.message }
    }
}

internal fun worldErrors(doc: AdventureDoc, rules: (World) -> List<WorldDefect>): List<String> =
    when (val mapped = doc.toWorld()) {
        is DocMapping.Invalid -> mapped.errors
        is DocMapping.Mapped -> rules(mapped.world).map { it.message }
    }

private fun PremiseDoc.toPromptJson() = promptJson.encodeToString(PremiseDoc.serializer(), this)

private fun AdventureDoc.toPromptJson() = promptJson.encodeToString(AdventureDoc.serializer(), this)

private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1fs", ms / 1000.0)

private fun ForgeOutcome.describe(): String = when (this) {
    is ForgeOutcome.Forged -> {
        val score = rounds.lastOrNull()?.critic?.overall?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "-"
        "forged '${doc.title}', ${rounds.size} critic round(s), last score $score: ${if (passed) "PASSED" else "best version kept"}"
    }
    is ForgeOutcome.Failed -> "FAILED at $step: $reason"
}
