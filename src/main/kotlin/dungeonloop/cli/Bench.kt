package dungeonloop.cli

import com.github.ajalt.mordant.rendering.BorderType
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.red
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.rendering.Whitespace
import com.github.ajalt.mordant.table.table
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.adventure.AdventureRepository
import dungeonloop.adventure.DocMapping
import dungeonloop.adventure.LoadResult
import dungeonloop.adventure.toWorld
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.domain.Dice
import dungeonloop.domain.World
import dungeonloop.domain.validatePlayable
import dungeonloop.i18n.Language
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.play.LawyerMode
import dungeonloop.play.PlayResult
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import dungeonloop.trace.fmt
import dungeonloop.trace.money
import dungeonloop.trace.safeForTerminal
import dungeonloop.trace.seconds
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** A bench scenario: which world, and the player inputs to replay. */
data class Scenario(val world: String, val inputs: List<String>)

/**
 * Scenario files: one player input per line. Blank lines and `#` comments are ignored, except a
 * `# world: <name>` header (`sample` = the built-in adventure, otherwise a saved adventure's name).
 */
fun parseScenario(text: String): Scenario {
    var world = "sample"
    val inputs = buildList {
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            when {
                line.startsWith("# world:") -> world = line.substringAfter(':').trim().ifEmpty { "sample" }
                line.startsWith("#") -> Unit
                else -> add(line)
            }
        }
    }
    return Scenario(world, inputs)
}

/** One engine's numbers after replaying a scenario. */
data class BenchResult(
    val engine: String,
    val inputs: Int,
    val routes: Map<String, Int>,
    val turnsPlayed: Int,
    val turnsAborted: Int,
    val llmCalls: Int,
    val toolCalls: Int,
    val stateChanges: Int,
    val violations: Int,
    val lawyerChecks: Int,
    val lawyerMismatches: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val wallMs: Long,
    val finalState: String,
)

/**
 * `--bench scenarios/<file>.txt`: replays the same inputs against both engines, on the same world
 * with the same dice seed, then prints a comparison table. The router is on for both. The rules lawyer
 * runs in AUDIT mode: it checks every narration but sends nothing back, so each engine is judged on
 * its own output. Real API calls: this costs money.
 */
@Component
@ConditionalOnProperty(name = ["dungeon.bench.scenario"])
class BenchRunner(
    private val terminal: Terminal,
    private val anthropic: AnthropicLlmClient,
    private val jsonlTracer: JsonlTracer,
    private val props: DungeonProperties,
) : ApplicationRunner {

    override fun run(args: ApplicationArguments) {
        val file = Path.of(props.bench.scenario!!)
        val scenario = try {
            parseScenario(Files.readString(file))
        } catch (e: IOException) {
            terminal.println(red("Cannot read the scenario $file: ${e.javaClass.simpleName}"))
            return
        }
        val world = world(scenario.world) ?: return
        if (scenario.inputs.isEmpty()) {
            terminal.println(red("The scenario $file has no input."))
            return
        }
        terminal.println(bold("Bench: ${scenario.inputs.size} inputs on '${world.title.safeForTerminal()}', dice seed ${props.bench.seed}"))
        val results = Game.ENGINES.map { run(it, scenario, world) }
        printTable(results)
        terminal.println(gray("Trace: ${jsonlTracer.path}"))
    }

    private fun run(engine: String, scenario: Scenario, world: World): BenchResult {
        terminal.println(bold("\n================ bench: the $engine engine ================"))
        val meter = UsageMeter()
        val tracer = FanOutTracer(listOf(meter, TerminalTracer(terminal, meter, props.trace.level), jsonlTracer))
        val llm = TracingLlmClient(anthropic, tracer, props.priceTable())
        val budget = TokenBudget(props.agent.sessionTokenBudget) { meter.session.usage.totalTokens }
        val factory = GameFactory(props)
        val game = factory.newGame(world, Language.EN, llm, tracer, budget, Dice.seeded(props.bench.seed)).also { it.switchTo(engine) }
        val pipeline = factory.pipeline(llm, tracer, budget, LawyerMode.AUDIT)

        var wallMs = 0L
        var aborted = 0
        for (input in scenario.inputs) {
            if (game.session.state.isOver) {
                terminal.println(gray("The game is over: the remaining inputs are skipped."))
                break
            }
            terminal.println(bold("\n> ${input.safeForTerminal()}"))
            val start = System.nanoTime()
            val result = try {
                pipeline.play(input, game.engine)
            } catch (e: RuntimeException) {
                terminal.println(red("Internal error: ${e.javaClass.simpleName}: ${e.message?.safeForTerminal()}"))
                null
            }
            wallMs += (System.nanoTime() - start) / 1_000_000
            when (result) {
                null -> aborted++
                is PlayResult.Answered -> say(result.reply)
                is PlayResult.Played -> when (val outcome = result.outcome) {
                    is TurnOutcome.Completed -> say(outcome.narration)
                    is TurnOutcome.Aborted -> {
                        aborted++
                        terminal.println(red("[turn aborted: ${outcome.reason.description}]"))
                    }
                }
            }
        }
        val totals = meter.session
        val state = game.session.state
        return BenchResult(
            engine = engine,
            inputs = scenario.inputs.size,
            routes = meter.routes,
            turnsPlayed = meter.turnsPlayed,
            turnsAborted = aborted,
            llmCalls = totals.llmCalls,
            toolCalls = totals.toolCalls,
            stateChanges = game.session.events.size,
            violations = totals.toolErrors + totals.rejectedActions,
            lawyerChecks = meter.lawyerChecks,
            lawyerMismatches = meter.lawyerMismatches,
            inputTokens = totals.usage.totalInputTokens,
            outputTokens = totals.usage.outputTokens,
            costUsd = totals.costUsd,
            wallMs = wallMs,
            finalState = "${state.player.location}, HP ${state.player.hp}, ${state.player.inventory.size} item(s)" +
                when {
                    state.isQuestComplete -> ", QUEST COMPLETE"
                    state.player.isDead -> ", DEAD"
                    else -> ""
                },
        )
    }

    private fun say(text: String) {
        terminal.println(text.safeForTerminal(), whitespace = Whitespace.PRE_WRAP)
    }

    private fun world(name: String): World? {
        if (name == "sample") return SampleWorld.english
        val doc = when (val loaded = AdventureRepository(Path.of(props.forge.dir)).load(name)) {
            is LoadResult.Loaded -> loaded.doc
            else -> {
                terminal.println(red("Cannot load the adventure '${name.safeForTerminal()}' named in the scenario ($loaded)."))
                return null
            }
        }
        val world = (doc.toWorld() as? DocMapping.Mapped)?.world
        if (world == null || validatePlayable(world).isNotEmpty()) {
            terminal.println(red("The adventure '$name' is not playable."))
            return null
        }
        return world
    }

    private fun printTable(results: List<BenchResult>) {
        fun row(name: String, value: (BenchResult) -> String) = listOf(name) + results.map(value)
        val rows = listOf(
            row("player inputs") { it.inputs.toString() },
            row("routed: ACTION / META / OFF_TOPIC") { r -> listOf("ACTION", "META", "OFF_TOPIC").joinToString(" / ") { (r.routes[it] ?: 0).toString() } },
            row("engine turns (aborted)") { "${it.turnsPlayed} (${it.turnsAborted})" },
            row("LLM calls (all components)") { it.llmCalls.toString() },
            row("tool calls") { it.toolCalls.toString() },
            row("state changes applied") { it.stateChanges.toString() },
            row("rule violations") { it.violations.toString() },
            row("rules-lawyer mismatches") { "${it.lawyerMismatches} / ${it.lawyerChecks} checks" },
            row("input tokens") { fmt(it.inputTokens) },
            row("output tokens") { fmt(it.outputTokens) },
            row("cost") { money(it.costUsd) },
            row("latency (total)") { seconds(it.wallMs) },
            row("latency per input") { seconds(if (it.inputs == 0) 0 else it.wallMs / it.inputs) },
            row("final state") { it.finalState.safeForTerminal() },
        )
        terminal.println()
        terminal.println(
            table {
                borderType = BorderType.ASCII
                header { row(*(listOf("metric") + results.map { it.engine }).toTypedArray()) }
                body { rows.forEach { row(*it.toTypedArray()) } }
            },
        )
        terminal.println(
            gray(
                "Rule violations = tool calls refused by the domain (agent) or proposed actions refused by the domain (workflow). " +
                    "The lawyer ran in audit mode: it checked every narration and fixed nothing.",
            ),
        )
    }
}
