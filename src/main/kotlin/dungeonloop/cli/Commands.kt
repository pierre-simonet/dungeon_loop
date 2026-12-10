package dungeonloop.cli

import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.green
import com.github.ajalt.mordant.rendering.TextColors.red
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.rendering.BorderType
import com.github.ajalt.mordant.table.table
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.agent.TokenBudget
import dungeonloop.agent.gm.GameMaster
import dungeonloop.domain.ItemId
import dungeonloop.domain.NpcId
import dungeonloop.trace.TraceLevel
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.Totals
import dungeonloop.trace.UsageMeter
import dungeonloop.trace.fmt
import dungeonloop.trace.money
import java.nio.file.Path
import java.util.Locale

enum class CommandResult { CONTINUE, QUIT }

/** Slash commands. None of them calls the LLM. */
class Commands(
    private val terminal: Terminal,
    private val terminalTracer: TerminalTracer,
    private val meter: UsageMeter,
    private val budget: TokenBudget,
    private val traceFile: Path,
) {
    fun handle(input: String, gm: GameMaster): CommandResult {
        val parts = input.trim().split(Regex("\\s+"))
        when (parts[0].lowercase()) {
            "/help" -> help()
            "/state" -> state(gm)
            "/stats" -> stats()
            "/trace" -> trace(parts.getOrNull(1))
            "/quit", "/exit" -> return CommandResult.QUIT
            else -> terminal.println(red("Unknown command '${parts[0]}'. Type /help."))
        }
        return CommandResult.CONTINUE
    }

    fun help() {
        terminal.println(
            """
            |Type what your character does, in free form: "I sneak past the goblin", "I open the chest".
            |Each line is one turn of the Game Master's agent loop.
            |
            |Commands (no LLM call):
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
        fun items(ids: Collection<ItemId>) = ids.joinToString { "${world.items.getValue(it).name} ($it)" }.ifEmpty { "-" }
        fun npcs(ids: Collection<NpcId>) = ids.joinToString { "${world.npcs.getValue(it).name} ($it)" }.ifEmpty { "-" }
        terminal.println(bold("${world.title} - after turn ${gm.turn}"))
        terminal.println("Quest:     ${world.goal.description} [$quest]")
        terminal.println("Location:  ${here.name} (${here.id})")
        terminal.println("  Exits:   ${here.exits.joinToString { "${it.to}${if (it.locked) " [locked]" else ""}" }}")
        terminal.println("  Items:   ${items(here.items)}")
        terminal.println("  NPCs:    ${npcs(here.npcs)}")
        terminal.println("Player:    HP ${state.player.hp}/${state.player.maxHp}")
        terminal.println("Inventory: ${items(state.player.inventory)}")
        terminal.println("Flags:     ${state.flags.entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "-" }}")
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
}
