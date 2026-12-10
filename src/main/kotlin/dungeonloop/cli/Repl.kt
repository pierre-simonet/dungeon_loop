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
import dungeonloop.domain.World
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.LlmClient
import dungeonloop.play.PlayResult
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.TerminalTracer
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

/** The interactive loop: read a line, run a command or a turn (router -> engine -> rules lawyer), print, repeat. */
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
    private val factory = GameFactory(props)
    private val pipeline = factory.pipeline(llm, tracer, budget)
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
    private val commands = Commands(
        terminal, terminalTracer, meter, budget, jsonlTracer.path, forge, AdventureRepository(adventuresDir), adventuresDir, pipeline,
    )
    private lateinit var game: Game

    override fun run(args: ApplicationArguments) {
        game = newGame(SampleWorld.world(props.language))
        intro()
        while (true) {
            terminal.print(bold("\n> "))
            val input = terminal.readLineOrNull(false)?.trim() ?: break
            when {
                input.isEmpty() -> continue
                input.lowercase() in BARE_QUIT_WORDS -> break
                input.startsWith("/") -> when (val result = commands.handle(input, game)) {
                    CommandResult.Quit -> break
                    CommandResult.Continue -> Unit
                    is CommandResult.StartGame -> {
                        game = newGame(result.world, engine = game.engineName)
                        intro()
                    }
                }
                game.session.state.isOver -> terminal.println(yellow("The adventure is over. /state to review it, /quit to leave."))
                else -> playTurn(input)
            }
        }
        terminal.println(gray("Trace saved to ${jsonlTracer.path}. Farewell!"))
    }

    private fun newGame(world: World, engine: String? = null): Game =
        factory.newGame(world, props.language, llm, tracer, budget).also { new -> engine?.let(new::switchTo) }

    private fun intro() {
        val world = game.session.state.world
        terminal.println(bold("\n=== ${world.title.safeForTerminal()} ==="))
        narrate(world.intro)
        terminal.println(yellow("Quest: ${world.goal.description.safeForTerminal()}"))
        if (!anthropic.isConfigured) {
            terminal.println(red("No API key: set $API_KEY_VARIABLE or put it in ${DOT_ENV_FILE.toAbsolutePath()}."))
            terminal.println(red("Commands work, but the Game Master cannot answer."))
        }
        terminal.println(gray("Engine: ${game.engineName} (/engine to switch). Type /help for commands. Trace: ${jsonlTracer.path}"))
    }

    private fun playTurn(input: String) {
        val result = try {
            pipeline.play(input, game.engine)
        } catch (e: RuntimeException) {
            terminal.println(red("Internal error: ${e.javaClass.simpleName}: ${e.message?.safeForTerminal()}"))
            return
        }
        when (result) {
            is PlayResult.Answered -> {
                narrate(result.reply)
                terminal.println(gray("(${result.route.name.lowercase()}: answered by the router, no Game Master turn)"))
            }
            is PlayResult.Played -> {
                game.turnPlayed()
                when (val outcome = result.outcome) {
                    is TurnOutcome.Completed -> narrate(outcome.narration)
                    is TurnOutcome.Aborted -> {
                        if (outcome.partialText.isNotBlank()) narrate(outcome.partialText)
                        terminal.println(red("[turn aborted: ${outcome.reason.description}]"))
                    }
                }
                if (result.corrected) terminal.println(gray("(narration corrected after the rules lawyer's check)"))
            }
        }
        val state = game.session.state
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
