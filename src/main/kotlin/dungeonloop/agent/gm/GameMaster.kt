package dungeonloop.agent.gm

import dungeonloop.agent.AgentSpec
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.runAgentTurn
import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.llm.ThinkingDisplay
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.sidequest.SideQuestForge

data class GameMasterSettings(
    val model: String,
    val maxIterations: Int,
    val maxTokens: Int,
    val effort: Effort?,
    val thinkingDisplay: ThinkingDisplay?,
)

/**
 * The Game Master agent: the generic agent loop + the GM's prompt and tools, one player turn at a time.
 * With [sideQuests], the GM can also call a workflow as a tool (spawn_side_quest).
 */
class GameMaster(
    override val session: GameSession,
    private val llm: LlmClient,
    private val tracer: Tracer,
    private val budget: TokenBudget,
    settings: GameMasterSettings,
    sideQuests: SideQuestForge? = null,
    maxSideQuests: Int = 2,
) : GameEngine {
    override val name = "agent"

    val agent = AgentSpec(
        name = "gm",
        model = settings.model,
        systemPrompt = gameMasterPrompt(session.state.world, sideQuests = sideQuests != null, language = session.language),
        tools = GameMasterTools(session, sideQuests, maxSideQuests).registry(),
        maxIterations = settings.maxIterations,
        maxTokens = settings.maxTokens,
        effort = settings.effort,
        thinkingDisplay = settings.thinkingDisplay,
    )

    var turn = 0
        private set

    override fun play(input: String): TurnOutcome {
        turn++
        tracer.record(TraceEvent.TurnStarted(turn, input))
        val outcome = runAgentTurn(agent, session.conversation, input, llm, tracer, budget)
        val label = when (outcome) {
            is TurnOutcome.Completed -> "completed in ${outcome.iterations} call(s)"
            is TurnOutcome.Aborted -> "ABORTED: ${outcome.reason.description}"
        }
        tracer.record(TraceEvent.TurnEnded(turn, label))
        return outcome
    }

    /**
     * The rules lawyer's critique goes into the same conversation, as one more loop run: the model
     * can call tools to make a claimed change real, or retell what actually happened.
     */
    override fun correct(critique: String): TurnOutcome = runAgentTurn(agent, session.conversation, critique, llm, tracer, budget)
}
