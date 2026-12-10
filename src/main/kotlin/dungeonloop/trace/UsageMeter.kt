package dungeonloop.trace

import dungeonloop.llm.Usage

data class Totals(
    val llmCalls: Int = 0,
    val usage: Usage = Usage.ZERO,
    val costUsd: Double = 0.0,
    /** Calls whose model had no price configured (their cost is not in costUsd). */
    val unpricedCalls: Int = 0,
    val toolCalls: Int = 0,
    val toolErrors: Int = 0,
    val aborts: Int = 0,
    /** Actions proposed by an LLM and refused by the domain (the workflow engine; the agent's show up as tool errors). */
    val rejectedActions: Int = 0,
) {
    internal fun plusCall(usage: Usage, cost: Double?) = copy(
        llmCalls = llmCalls + 1,
        usage = this.usage + usage,
        costUsd = costUsd + (cost ?: 0.0),
        unpricedCalls = unpricedCalls + if (cost == null) 1 else 0,
    )

    internal fun plusTool(isError: Boolean) = copy(toolCalls = toolCalls + 1, toolErrors = toolErrors + if (isError) 1 else 0)
    internal fun plusAbort() = copy(aborts = aborts + 1)
    internal fun plusRejected() = copy(rejectedActions = rejectedActions + 1)
}

/**
 * Aggregates the trace into running totals: per session, per player turn and per component.
 * It is just another subscriber of the trace, so whatever is in the trace is what gets counted.
 * `turn` restarts on each player turn and on each workflow (so a workflow's totals can be shown
 * when it ends); components are keyed by [dungeonloop.llm.CallSite.component] only.
 *
 * Thread-safe: writes are synchronized and the immutable totals are published through volatile
 * fields, so other threads (e.g. parallel workflow steps) can read them without locking.
 */
class UsageMeter : Tracer {
    @Volatile var session = Totals(); private set
    @Volatile var turn = Totals(); private set
    @Volatile var turnNumber = 0; private set

    /** Player turns played by an engine (inputs the router sent elsewhere are not turns). */
    @Volatile var turnsPlayed = 0; private set

    /** How many inputs the router sent to each route (META, ACTION, OFF_TOPIC). */
    @Volatile var routes: Map<String, Int> = emptyMap(); private set

    @Volatile var lawyerChecks = 0; private set
    @Volatile var lawyerMismatches = 0; private set
    private val components = linkedMapOf<String, Totals>()

    val byComponent: Map<String, Totals> @Synchronized get() = components.toMap()

    @Synchronized
    override fun record(event: TraceEvent) {
        when (event) {
            is TraceEvent.TurnStarted -> {
                turnNumber = event.turn
                turnsPlayed++
                turn = Totals()
            }
            is TraceEvent.Routed -> routes = routes + (event.route to (routes[event.route] ?: 0) + 1)
            is TraceEvent.LawyerChecked -> {
                lawyerChecks++
                if (event.issues.isNotEmpty()) lawyerMismatches++
            }
            is TraceEvent.ActionRejected -> update(event.caller.component) { it.plusRejected() }
            is TraceEvent.WorkflowStarted -> if (!event.nested) turn = Totals()
            is TraceEvent.LlmCallCompleted -> update(event.caller.component) { it.plusCall(event.response.usage, event.costUsd) }
            is TraceEvent.ToolExecuted -> update(event.caller.component) { it.plusTool(event.result.isError) }
            is TraceEvent.LoopAborted -> update(event.caller.component) { it.plusAbort() }
            else -> Unit
        }
    }

    private fun update(component: String, change: (Totals) -> Totals) {
        session = change(session)
        turn = change(turn)
        components[component] = change(components[component] ?: Totals())
    }
}
