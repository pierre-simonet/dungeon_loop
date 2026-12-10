package dungeonloop.cli

import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.green
import com.github.ajalt.mordant.rendering.TextColors.red
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.rendering.BorderType
import com.github.ajalt.mordant.table.table
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.adventure.AdventureRepository
import dungeonloop.adventure.DocMapping
import dungeonloop.adventure.LoadResult
import dungeonloop.adventure.toWorld
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.gm.GameMaster
import dungeonloop.domain.ItemId
import dungeonloop.domain.NpcId
import dungeonloop.domain.World
import dungeonloop.domain.validatePlayable
import dungeonloop.trace.TraceLevel
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.Totals
import dungeonloop.trace.UsageMeter
import dungeonloop.trace.fmt
import dungeonloop.trace.money
import dungeonloop.trace.safeForTerminal
import dungeonloop.workflow.forge.AdventureForge
import dungeonloop.workflow.forge.ForgeOutcome
import java.io.IOException
import java.nio.file.Path
import java.util.Locale

sealed interface CommandResult {
    data object Continue : CommandResult
    data object Quit : CommandResult

    /** Start a new game on [world] (after /new or /load); [name] is the adventure's slug. */
    data class StartGame(val world: World, val name: String) : CommandResult
}

/** Slash commands. Only /new calls the LLM (the Forge workflow). */
class Commands(
    private val terminal: Terminal,
    private val terminalTracer: TerminalTracer,
    private val meter: UsageMeter,
    private val budget: TokenBudget,
    private val traceFile: Path,
    private val forge: AdventureForge,
    private val adventures: AdventureRepository,
    private val adventuresDir: Path,
) {
    fun handle(input: String, gm: GameMaster): CommandResult {
        val command = input.trim().substringBefore(' ').lowercase()
        val argument = input.trim().substringAfter(' ', missingDelimiterValue = "").trim()
        when (command) {
            "/help" -> help()
            "/state" -> state(gm)
            "/stats" -> stats()
            "/trace" -> trace(argument.ifEmpty { null })
            "/new" -> return new(argument)
            "/load" -> return load(argument.ifEmpty { null })
            "/quit", "/exit" -> return CommandResult.Quit
            else -> terminal.println(red("Unknown command '${command.safeForTerminal()}'. Type /help."))
        }
        return CommandResult.Continue
    }

    /** The Forge: a workflow of LLM calls generates, checks and saves a new adventure. */
    private fun new(theme: String): CommandResult {
        val clean = theme.safeForTerminal().trim()
        if (clean.isEmpty() || clean.length > AdventureForge.MAX_THEME) {
            terminal.println(red("Usage: /new <theme>, 1 to ${AdventureForge.MAX_THEME} characters. Example: /new haunted lighthouse"))
            return CommandResult.Continue
        }
        terminal.println(gray("Forging an adventure about \"$clean\": a fixed sequence of LLM calls, watch the trace..."))
        val outcome = try {
            forge.forge(clean)
        } catch (e: RuntimeException) { // a bug or an unexpected SDK error must not end the session
            terminal.println(red("Internal error in the Forge: ${e.javaClass.simpleName}: ${e.message?.safeForTerminal()}"))
            terminal.println(gray("You are still in the current adventure."))
            return CommandResult.Continue
        }
        return when (outcome) {
            is ForgeOutcome.Failed -> {
                terminal.println(red("The Forge failed at '${outcome.step}': ${outcome.reason.safeForTerminal()}"))
                outcome.errors.take(MAX_ERRORS_SHOWN).forEach { terminal.println(red("  - ${it.safeForTerminal()}")) }
                terminal.println(gray("You are still in the current adventure."))
                CommandResult.Continue
            }
            is ForgeOutcome.Forged -> {
                if (!outcome.passed) terminal.println(yellow("The critic never reached the pass score: the best version is kept."))
                val name = try {
                    adventures.save(clean, outcome.doc).also { terminal.println(green("Saved: ${adventuresDir.resolve("$it.json")} (/load $it)")) }
                } catch (e: IOException) {
                    terminal.println(red("Could not save the adventure (${e.javaClass.simpleName}); playing it anyway."))
                    "unsaved"
                }
                CommandResult.StartGame(outcome.world, name)
            }
        }
    }

    /** Files are untrusted (hand-edited, copied): mapped and validated like the Forge's own output. */
    private fun load(name: String?): CommandResult {
        if (name == null) {
            val names = adventures.list()
            terminal.println("Adventures in $adventuresDir: ${names.joinToString().ifEmpty { "none yet (/new <theme>)" }}")
            terminal.println(gray("Built in: $SAMPLE (The Moonstone of Brackenford). Usage: /load <name>"))
            return CommandResult.Continue
        }
        if (name == SAMPLE) return CommandResult.StartGame(SampleWorld.world, SAMPLE)
        val doc = when (val loaded = adventures.load(name)) {
            is LoadResult.Loaded -> loaded.doc
            is LoadResult.NotFound -> return refuse("No adventure named '$name'. /load lists them.")
            is LoadResult.InvalidSlug -> return refuse("Invalid name: use one listed by /load (lowercase letters, digits and dashes).")
            is LoadResult.Corrupt -> return refuse("Cannot read '$name': ${loaded.reason}")
        }
        val world = when (val mapped = doc.toWorld()) {
            is DocMapping.Invalid -> return refuse("'$name' is not a valid adventure", mapped.errors)
            is DocMapping.Mapped -> mapped.world
        }
        val defects = validatePlayable(world)
        if (defects.isNotEmpty()) return refuse("'$name' is not playable", defects.map { it.message })
        return CommandResult.StartGame(world, name)
    }

    private fun refuse(message: String, errors: List<String> = emptyList()): CommandResult {
        terminal.println(red(message.safeForTerminal()))
        errors.take(MAX_ERRORS_SHOWN).forEach { terminal.println(red("  - ${it.safeForTerminal()}")) }
        return CommandResult.Continue
    }

    fun help() {
        terminal.println(
            """
            |Type what your character does, in free form: "I sneak past the goblin", "I open the chest".
            |Each line is one turn of the Game Master's agent loop.
            |
            |Commands:
            |  /new <theme>               forge a new adventure (a workflow of LLM calls), then play it
            |  /load [name]               list the saved adventures, or play one ("sample" = the built-in one)
            |  /help                      this help
            |  /state                     the game state, straight from the domain
            |  /stats                     tokens, cost and calls per component
            |  /trace off|summary|full    trace verbosity (full also prints the exact messages sent)
            |  /quit                      leave (also: quit, exit)
            """.trimMargin(),
        )
    }

    private fun state(gm: GameMaster) {
        val state = gm.session.state
        val world = state.world
        val here = state.currentLocation
        val quest = when {
            state.isQuestComplete -> green("COMPLETE")
            state.player.isDead -> red("FAILED (player dead)")
            else -> yellow("in progress")
        }
        fun items(ids: Collection<ItemId>) = ids.joinToString { "${world.items.getValue(it).name.safeForTerminal()} ($it)" }.ifEmpty { "-" }
        fun npcs(ids: Collection<NpcId>) = ids.joinToString { "${world.npcs.getValue(it).name.safeForTerminal()} ($it)" }.ifEmpty { "-" }
        terminal.println(bold("${world.title.safeForTerminal()} - after turn ${gm.turn}"))
        terminal.println("Quest:     ${world.goal.description.safeForTerminal()} [$quest]")
        terminal.println("Location:  ${here.name.safeForTerminal()} (${here.id})")
        terminal.println("  Exits:   ${here.exits.joinToString { "${it.to}${if (it.locked) " [locked]" else ""}" }}")
        terminal.println("  Items:   ${items(here.items)}")
        terminal.println("  NPCs:    ${npcs(here.npcs)}")
        terminal.println("Player:    HP ${state.player.hp}/${state.player.maxHp}")
        terminal.println("Inventory: ${items(state.player.inventory)}")
        terminal.println("Flags:     ${state.flags.entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "-" }.safeForTerminal()}")
        terminal.println(gray("GM conversation: ${gm.session.conversation.messages.size} messages"))
    }

    private fun stats() {
        fun Totals.row(name: String) = listOf(
            name, llmCalls.toString(), fmt(usage.totalInputTokens), fmt(usage.cacheReadInputTokens), fmt(usage.cacheCreationInputTokens),
            fmt(usage.outputTokens), money(costUsd) + if (unpricedCalls > 0) " (+$unpricedCalls unpriced)" else "",
            "$toolCalls ($toolErrors)", aborts.toString(),
        )
        val session = meter.session
        terminal.println(
            table {
                borderType = BorderType.ASCII // renders the same in every console code page
                header { row("component", "calls", "input", "cache rd", "cache wr", "output", "cost", "tools (err)", "aborts") }
                body { meter.byComponent.forEach { (name, totals) -> row(*totals.row(name).toTypedArray()) } }
                footer { row(*session.row("session").toTypedArray()) }
            },
        )
        val used = budget.usedTokens()
        terminal.println(
            "Session token budget: ${fmt(used)} / ${fmt(budget.limit)} " +
                "(${String.format(Locale.ROOT, "%.1f", 100.0 * used / budget.limit)}%)",
        )
        terminal.println(gray("Estimated from dungeon.pricing in application.yml. \"input\" is the total: it includes cache rd and cache wr."))
        terminal.println(gray("Trace file: $traceFile"))
    }

    private fun trace(level: String?) {
        if (level == null) {
            terminal.println("Trace level: ${terminalTracer.level.name.lowercase()}")
            return
        }
        val parsed = TraceLevel.entries.firstOrNull { it.name.equals(level, ignoreCase = true) }
        if (parsed == null) {
            terminal.println(red("Usage: /trace off|summary|full"))
        } else {
            terminalTracer.level = parsed
            terminal.println(gray("Trace level: ${parsed.name.lowercase()}"))
        }
    }

    private companion object {
        const val SAMPLE = "sample"
        const val MAX_ERRORS_SHOWN = 8
    }
}
