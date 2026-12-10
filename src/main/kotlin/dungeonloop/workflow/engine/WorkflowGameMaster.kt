package dungeonloop.workflow.engine

import dungeonloop.agent.AbortReason
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.gm.GameEngine
import dungeonloop.agent.gm.GameSession
import dungeonloop.domain.RuleResult
import dungeonloop.domain.apply
import dungeonloop.domain.describe
import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.Message
import dungeonloop.llm.StopReason
import dungeonloop.llm.ThinkingDisplay
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.StepResult
import dungeonloop.workflow.runGatedStep
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

data class WorkflowEngineSettings(
    /** The classifier: a cheap model (Haiku). */
    val classifierModel: String,
    /** Resolution and narration: the agent Game Master's model, for a fair comparison. */
    val writerModel: String,
    val maxTokens: Int = 16_000,
    val effort: Effort? = Effort.LOW,
    val thinkingDisplay: ThinkingDisplay? = ThinkingDisplay.SUMMARIZED,
    val maxRetries: Int = 1,
    /** Recent (input, narration) pairs given to the resolve and narrate steps. */
    val historyTurns: Int = 3,
)

/**
 * The workflow Game Master: the agent Game Master's job, but the CODE drives. Every turn runs the
 * same fixed steps:
 * 1. classify the input (cheap model, structured output, gated);
 * 2. roll 1d20 against the classifier's difficulty when it asks for a roll (the game's dice, never the model);
 * 3. resolve: ONE call returns the turn's state diff as a list of actions (structured output, gated on structure only);
 * 4. apply each action through the domain; a refused action is traced and dropped, never retried;
 * 5. narrate from what was actually applied (plain text).
 * The trade-off the bench measures: the agent can react to a tool error within its turn, this engine cannot.
 */
class WorkflowGameMaster(
    override val session: GameSession,
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    private val settings: WorkflowEngineSettings,
) : GameEngine {
    override val name = "workflow"

    private val narrateSystem = EnginePrompts.narrateSystem(session.state.world, session.language)

    var turn = 0
        private set

    /** The recent turns, oldest first: the engine's only memory, bounded. */
    private val history = ArrayDeque<PlayedTurn>()

    override fun play(input: String): TurnOutcome {
        turn++
        tracer.record(TraceEvent.TurnStarted(turn, input))
        val outcome = runTurn(input)
        val label = when (outcome) {
            is TurnOutcome.Completed -> "completed in ${outcome.iterations} call(s)"
            is TurnOutcome.Aborted -> "ABORTED: ${outcome.reason.description}"
        }
        tracer.record(TraceEvent.TurnEnded(turn, label))
        return outcome
    }

    /**
     * One narration call: the critique is appended to this turn's narration call (the previous answer
     * replayed as is), and the new narration replaces the old one in the history.
     */
    override fun correct(critique: String): TurnOutcome {
        val last = history.lastOrNull()?.takeIf { it.turn == turn }
            ?: return TurnOutcome.Aborted(AbortReason.LlmFailure("no narration of this turn to correct"), "", 0)
        exhausted()?.let { return TurnOutcome.Aborted(it, "", 0) }
        val messages = last.narrateCall + Message.user(EnginePrompts.correction(critique))
        return when (val told = narrate(messages, CallSite(NARRATE, detail = "correction"))) {
            is Told.Failed -> TurnOutcome.Aborted(AbortReason.LlmFailure(told.reason), "", 1)
            is Told.Narration -> {
                history[history.lastIndex] = last.copy(narration = told.text, narrateCall = messages + Message.assistant(told.content))
                TurnOutcome.Completed(told.text, 1)
            }
        }
    }

    private fun runTurn(input: String): TurnOutcome {
        if (session.state.isOver) return TurnOutcome.Completed(EnginePrompts.gameOver(session.state, session.language), 0)
        var calls = 0
        fun abort(reason: AbortReason) = TurnOutcome.Aborted(reason, "", calls)

        // 1. Classify.
        exhausted()?.let { return abort(it) }
        val classified = classify(input).also { calls += it.attempts }
        val classification = classified.valueOr { return abort(failure("classify", it)) }

        // 2. Roll, only when the outcome is uncertain.
        val roll = if (classification.needsRoll) roll(classification.difficulty) else null

        // 3. Resolve the state diff.
        exhausted()?.let { return abort(it) }
        val resolved = resolve(input, classification, roll).also { calls += it.attempts }
        val resolution = resolved.valueOr { return abort(failure("resolve", it)) }

        // 4. Apply it through the domain.
        val results = resolution.actions.map(::applyAction)

        // 5. Narrate what was applied.
        exhausted()?.let { return abort(it) }
        val messages = listOf(Message.user(EnginePrompts.narrate(session.state, input, roll, results, recent())))
        calls++
        return when (val told = narrate(messages, CallSite(NARRATE))) {
            is Told.Failed -> abort(AbortReason.LlmFailure(told.reason))
            is Told.Narration -> {
                remember(PlayedTurn(turn, input, told.text, messages + Message.assistant(told.content)))
                TurnOutcome.Completed(told.text, calls)
            }
        }
    }

    private fun classify(input: String) = gatedStep(
        CLASSIFY, settings.classifierModel, EnginePrompts.classifySystem, EngineSchemas.classify,
        EnginePrompts.classify(session.state, input), ClassificationDoc.serializer(), ::classificationErrors,
    )

    private fun resolve(input: String, classification: ClassificationDoc, roll: RollCheck?) = gatedStep(
        RESOLVE, settings.writerModel, EnginePrompts.resolveSystem, EngineSchemas.resolve,
        EnginePrompts.resolve(session.state, input, classification, roll, recent()), ResolutionDoc.serializer(), ::resolutionErrors,
    )

    private fun roll(difficulty: Int): RollCheck {
        val roll = when (val result = session.dice.roll(ROLL)) {
            is RuleResult.Ok -> result.value
            is RuleResult.Violated -> error("'$ROLL' must be valid dice notation: ${result.violation.message}")
        }
        return RollCheck(roll, difficulty).also { tracer.record(TraceEvent.StepFinished(WORKFLOW, "roll", it.describe(), 0)) }
    }

    /** The domain decides. A refusal is traced and dropped: no retry, unlike the agent after a tool error. */
    private fun applyAction(doc: ActionDoc): ActionResult {
        val action = doc.toAction()
        return when (val result = session.apply(session.state.apply(action))) {
            is RuleResult.Ok -> ActionResult.Applied(action, result.value.event)
            is RuleResult.Violated -> {
                tracer.record(TraceEvent.ActionRejected(CallSite(RESOLVE), action.describe(), result.violation.message))
                ActionResult.Rejected(action, result.violation.message)
            }
        }
    }

    private fun narrate(messages: List<Message>, caller: CallSite): Told {
        val request = LlmRequest(
            caller = caller,
            model = settings.writerModel,
            system = narrateSystem,
            messages = messages,
            maxTokens = settings.maxTokens,
            effort = settings.effort,
            thinkingDisplay = settings.thinkingDisplay,
        )
        val response = try {
            llm.complete(request)
        } catch (e: LlmException) {
            return Told.Failed("narrate: ${e.message}")
        }
        return when (val stop = response.stopReason) {
            StopReason.EndTurn -> Told.Narration(response.text.trim(), response.content)
            StopReason.ToolUse -> Told.Failed("narrate: the model stopped with tool_use")
            StopReason.MaxTokens -> Told.Failed("narrate: the narration was cut off by max_tokens")
            is StopReason.Refusal -> Told.Failed("narrate: the model refused${stop.category?.let { " ($it)" }.orEmpty()}")
            is StopReason.Other -> Told.Failed("narrate: the model stopped with ${stop.raw}")
        }
    }

    private fun <T> gatedStep(
        component: String,
        model: String,
        system: String,
        schema: JsonObject,
        prompt: String,
        serializer: KSerializer<T>,
        validate: (T) -> List<String>,
    ): StepResult<T> = runGatedStep(
        caller = CallSite(component),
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
        parse = { text -> engineJson.decodeFromString(serializer, text) },
        validate = validate,
    )

    private fun exhausted(): AbortReason? =
        if (budget.isExhausted()) AbortReason.TokenBudgetExhausted(budget.usedTokens(), budget.limit) else null

    /** A step that gave up. If the budget ran out meanwhile (between two attempts), that is the reason. */
    private fun failure(step: String, failed: StepResult.Failed): AbortReason = exhausted()
        ?: AbortReason.LlmFailure("$step: ${failed.reason}${if (failed.errors.isEmpty()) "" else " (${failed.errors.joinToString("; ")})"}")

    private fun remember(played: PlayedTurn) {
        history.addLast(played)
        while (history.size > maxOf(settings.historyTurns, 1)) history.removeFirst() // correct() needs the last one
    }

    private fun recent(): List<PastTurn> = history.takeLast(settings.historyTurns).map { PastTurn(it.input, it.narration) }

    /** A completed turn: [narrateCall] is its narration call (prompt and answer), so correct() can append to it. */
    private data class PlayedTurn(val turn: Int, val input: String, val narration: String, val narrateCall: List<Message>)

    private sealed interface Told {
        data class Narration(val text: String, val content: List<ContentBlock>) : Told
        data class Failed(val reason: String) : Told
    }

    companion object {
        const val WORKFLOW = "engine"
        private const val CLASSIFY = "$WORKFLOW.classify"
        private const val RESOLVE = "$WORKFLOW.resolve"
        private const val NARRATE = "$WORKFLOW.narrate"
        private const val ROLL = "1d20"
    }
}

private inline fun <T> StepResult<T>.valueOr(onFailure: (StepResult.Failed) -> Nothing): T = when (this) {
    is StepResult.Passed -> value
    is StepResult.Failed -> onFailure(this)
}
