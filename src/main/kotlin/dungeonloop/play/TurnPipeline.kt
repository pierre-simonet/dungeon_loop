package dungeonloop.play

import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.gm.GameEngine
import dungeonloop.llm.CallSite
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.lawyer.RulesLawyer
import dungeonloop.workflow.lawyer.Verdict
import dungeonloop.workflow.routing.Route
import dungeonloop.workflow.routing.Router

/** What the rules lawyer does after a turn: check and send the critique back once, only check, or nothing. */
enum class LawyerMode { CORRECT, AUDIT, OFF }

/** What happened to one player input. */
sealed interface PlayResult {
    /** The router answered (META) or declined (OFF_TOPIC): no engine turn. */
    data class Answered(val route: Route, val reply: String) : PlayResult

    /**
     * An engine played the turn. [outcome] is the final one: the correction's when the rules lawyer
     * sent its critique back. [verdict] is null when the lawyer was off or could not decide.
     */
    data class Played(val outcome: TurnOutcome, val verdict: Verdict?, val corrected: Boolean) : PlayResult
}

/**
 * Phase 3: one player input through the combination of patterns.
 *
 *     input -> router (workflow step) -> engine turn (agent loop or workflow) -> rules lawyer (evaluator)
 *
 * The code decides this sequence; inside the engine, the agent engine lets the model decide.
 */
class TurnPipeline(
    /** null = routing off: every input goes to the engine. */
    private val router: Router?,
    private val lawyer: RulesLawyer,
    private val tracer: Tracer,
    @Volatile var lawyerMode: LawyerMode,
) {
    fun play(input: String, engine: GameEngine): PlayResult {
        val decision = router?.route(input, engine.session.state, engine.session.language)
        if (decision != null && decision.route != Route.ACTION) return PlayResult.Answered(decision.route, decision.reply)

        val before = engine.session.events.size
        val outcome = engine.play(input)
        if (outcome !is TurnOutcome.Completed || lawyerMode == LawyerMode.OFF) return PlayResult.Played(outcome, null, corrected = false)

        val changes = engine.session.events.drop(before)
        val verdict = lawyer.check(input, outcome.narration, changes, engine.session.state)
            ?: return PlayResult.Played(outcome, null, corrected = false) // the check itself failed: carry on
        val correcting = !verdict.consistent && lawyerMode == LawyerMode.CORRECT
        tracer.record(TraceEvent.LawyerChecked(CallSite("lawyer"), verdict.issues, correcting))
        if (!correcting) return PlayResult.Played(outcome, verdict, corrected = false)

        // The evaluator's critique goes back to the engine, once. No second check: the loop is bounded.
        return when (val fixed = engine.correct(lawyer.critique(verdict))) {
            is TurnOutcome.Completed -> PlayResult.Played(fixed, verdict, corrected = true)
            is TurnOutcome.Aborted -> PlayResult.Played(outcome, verdict, corrected = false) // keep the original narration
        }
    }
}
