package dungeonloop.cli

import dungeonloop.agent.TokenBudget
import dungeonloop.agent.gm.GameEngine
import dungeonloop.agent.gm.GameMaster
import dungeonloop.agent.gm.GameMasterSettings
import dungeonloop.agent.gm.GameSession
import dungeonloop.domain.Dice
import dungeonloop.domain.GameState
import dungeonloop.domain.World
import dungeonloop.i18n.Language
import dungeonloop.llm.LlmClient
import dungeonloop.play.LawyerMode
import dungeonloop.play.TurnPipeline
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.engine.WorkflowEngineSettings
import dungeonloop.workflow.engine.WorkflowGameMaster
import dungeonloop.workflow.lawyer.LawyerSettings
import dungeonloop.workflow.lawyer.RulesLawyer
import dungeonloop.workflow.routing.Router
import dungeonloop.workflow.routing.RouterSettings
import dungeonloop.workflow.sidequest.SideQuestForge
import dungeonloop.workflow.sidequest.SideQuestSettings

/**
 * One adventure in play: the session (the state) that both engines share, the two engines, and
 * which one plays the next turn. Switching engines keeps the state; each engine keeps its own memory
 * (the agent's conversation, the workflow's recent history).
 */
class Game(val session: GameSession, private val engines: Map<String, GameEngine>, initial: String) {
    var engineName: String = initial
        private set

    val engine: GameEngine get() = engines.getValue(engineName)

    /** Inputs played by an engine (the router's answers are not turns). */
    var turns: Int = 0
        private set

    fun switchTo(name: String): Boolean {
        if (name !in engines) return false
        engineName = name
        return true
    }

    fun turnPlayed() {
        turns++
    }

    companion object {
        val ENGINES = listOf("agent", "workflow")
    }
}

/** The same wiring for the REPL and the bench: games, their two engines, and the turn pipeline. */
class GameFactory(private val props: DungeonProperties) {

    /** [language]: the story's language for this whole game (the menus may change later; the story does not). */
    fun newGame(world: World, language: Language, llm: LlmClient, tracer: Tracer, budget: TokenBudget, dice: Dice = defaultDice()): Game {
        val session = GameSession(GameState.start(world, maxHp = props.player.maxHp), dice, language, tracer)
        tracer.record(TraceEvent.SessionStarted(world.title, models()))
        val sideQuests = if (props.sideQuest.maxPerSession > 0) {
            SideQuestForge(llm, tracer, budget, SideQuestSettings(model = props.models.forge))
        } else {
            null
        }
        val agent = GameMaster(
            session,
            llm,
            tracer,
            budget,
            GameMasterSettings(
                model = props.models.gameMaster,
                maxIterations = props.agent.maxIterations,
                maxTokens = props.agent.maxTokens,
                effort = props.agent.effort,
                thinkingDisplay = props.agent.thinkingDisplay,
            ),
            sideQuests = sideQuests,
            maxSideQuests = props.sideQuest.maxPerSession,
        )
        val workflow = WorkflowGameMaster(
            session,
            llm,
            tracer,
            budget,
            WorkflowEngineSettings(
                classifierModel = props.models.cheap,
                writerModel = props.models.gameMaster,
                maxTokens = props.engine.workflowMaxTokens,
                effort = props.engine.workflowEffort,
                thinkingDisplay = props.agent.thinkingDisplay,
                historyTurns = props.engine.historyTurns,
            ),
        )
        val initial = props.engine.default.takeIf { it in Game.ENGINES } ?: "agent"
        return Game(session, mapOf(agent.name to agent, workflow.name to workflow), initial)
    }

    fun pipeline(llm: LlmClient, tracer: Tracer, budget: TokenBudget, lawyerMode: LawyerMode? = null) = TurnPipeline(
        router = if (props.router.enabled) Router(llm, tracer, budget, RouterSettings(model = props.models.cheap)) else null,
        lawyer = RulesLawyer(llm, tracer, budget, LawyerSettings(model = props.models.cheap)),
        tracer = tracer,
        lawyerMode = lawyerMode ?: if (props.lawyer.enabled) LawyerMode.CORRECT else LawyerMode.OFF,
    )

    fun defaultDice(): Dice = props.diceSeed?.let { Dice.seeded(it) } ?: Dice.unseeded()

    private fun models() = mapOf(
        "game_master" to props.models.gameMaster,
        "cheap" to props.models.cheap,
        "forge" to props.models.forge,
    )
}
