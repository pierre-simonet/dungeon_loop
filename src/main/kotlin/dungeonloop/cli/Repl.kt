package dungeonloop.cli

import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.green
import com.github.ajalt.mordant.rendering.TextColors.red
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.rendering.Whitespace
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.adventure.AdventureRepository
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.gm.GameMaster
import dungeonloop.agent.gm.GameMasterSettings
import dungeonloop.agent.gm.GameSession
import dungeonloop.domain.Dice
import dungeonloop.domain.GameState
import dungeonloop.domain.World
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.LlmClient
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.trace.UsageMeter
import dungeonloop.trace.safeForTerminal
import dungeonloop.workflow.forge.AdventureForge
import dungeonloop.workflow.forge.ForgeSettings
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.nio.file.Path

/** The interactive loop: read a line, run a command or a GM turn, print, repeat. */
@Component
@ConditionalOnProperty(name = ["dungeon.repl.enabled"], havingValue = "true", matchIfMissing = true)
class Repl(
    private val terminal: Terminal,
    private val tracer: Tracer,
    terminalTracer: TerminalTracer,
    private val jsonlTracer: JsonlTracer,
    private val meter: UsageMeter,
    private val llm: LlmClient,
    private val anthropic: AnthropicLlmClient,
    private val props: DungeonProperties,
) : ApplicationRunner {

    private val budget = TokenBudget(props.agent.sessionTokenBudget) { meter.session.usage.totalTokens }
    private val adventuresDir = Path.of(props.forge.dir)
    private val forge = AdventureForge(
        llm,
        tracer,
        budget,
        ForgeSettings(
            writerModel = props.models.forge,
            criticModel = props.models.cheap,
            personaModel = props.models.cheap,
            maxRetries = props.forge.maxRetries,
            maxFixRounds = props.forge.maxFixRounds,
            passScore = props.forge.passScore,
            maxTokens = props.forge.maxTokens,
            effort = props.forge.effort,
            thinkingDisplay = props.forge.thinkingDisplay,
        ),
    )
    private val commands =
        Commands(terminal, terminalTracer, meter, budget, jsonlTracer.path, forge, AdventureRepository(adventuresDir), adventuresDir)
    private lateinit var gm: GameMaster

    override fun run(args: ApplicationArguments) {
        gm = newGame(SampleWorld.world)
        intro()
        while (true) {
            terminal.print(bold("\n> "))
            val input = terminal.readLineOrNull(false)?.trim() ?: break
            when {
                input.isEmpty() -> continue
                input.lowercase() in BARE_QUIT_WORDS -> break
                input.startsWith("/") -> when (val result = commands.handle(input, gm)) {
                    CommandResult.Quit -> break
                    CommandResult.Continue -> Unit
                    is CommandResult.StartGame -> {
                        gm = newGame(result.world)
                        intro()
                    }
                }
                gm.session.state.isOver -> terminal.println(yellow("The adventure is over. /state to review it, /quit to leave."))
                else -> playTurn(input)
            }
        }
        terminal.println(gray("Trace saved to ${jsonlTracer.path}. Farewell!"))
    }

    private fun newGame(world: World): GameMaster {
        val dice = props.diceSeed?.let { Dice.seeded(it) } ?: Dice.unseeded()
        val session = GameSession(GameState.start(world, maxHp = props.player.maxHp), dice, tracer)
        val settings = GameMasterSettings(
            model = props.models.gameMaster,
            maxIterations = props.agent.maxIterations,
            maxTokens = props.agent.maxTokens,
            effort = props.agent.effort,
            thinkingDisplay = props.agent.thinkingDisplay,
        )
        tracer.record(TraceEvent.SessionStarted(world.title, mapOf("game_master" to props.models.gameMaster)))
        return GameMaster(session, llm, tracer, budget, settings)
    }

    private fun intro() {
        val world = gm.session.state.world
        terminal.println(bold("\n=== ${world.title.safeForTerminal()} ==="))
        narrate(world.intro)
        terminal.println(yellow("Quest: ${world.goal.description.safeForTerminal()}"))
        if (!anthropic.isConfigured) {
            terminal.println(red("No API key: set $API_KEY_VARIABLE or put it in ${DOT_ENV_FILE.toAbsolutePath()}."))
            terminal.println(red("Commands work, but the Game Master cannot answer."))
        }
        terminal.println(gray("Type /help for commands. Trace: ${jsonlTracer.path}"))
    }

    private fun playTurn(input: String) {
        val outcome = try {
            gm.play(input)
        } catch (e: RuntimeException) {
            terminal.println(red("Internal error: ${e.javaClass.simpleName}: ${e.message}"))
            return
        }
        when (outcome) {
            is TurnOutcome.Completed -> narrate(outcome.narration)
            is TurnOutcome.Aborted -> {
                if (outcome.partialText.isNotBlank()) narrate(outcome.partialText)
                terminal.println(red("[turn aborted: ${outcome.reason.description}]"))
            }
        }
        val state = gm.session.state
        when {
            state.isQuestComplete -> terminal.println((green + bold)("\n*** QUEST COMPLETE ***"))
            state.player.isDead -> terminal.println((red + bold)("\n*** YOU DIED ***"))
        }
    }

    private fun narrate(text: String) {
        terminal.println()
        terminal.println(text.safeForTerminal(), whitespace = Whitespace.PRE_WRAP)
    }

    private companion object {
        /** Whole lines (trimmed, any case) that leave like /quit instead of being sent to the Game Master. */
        val BARE_QUIT_WORDS = setOf("quit", "exit")
    }
}
