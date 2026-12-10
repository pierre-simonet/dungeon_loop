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
import dungeonloop.domain.ItemId
import dungeonloop.domain.NpcId
import dungeonloop.domain.World
import dungeonloop.domain.validatePlayable
import dungeonloop.i18n.Language
import dungeonloop.play.LawyerMode
import dungeonloop.play.TurnPipeline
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
    private val pipeline: TurnPipeline,
    private val ui: UiLanguage,
) {
    private val text: Messages get() = ui.messages

    fun handle(input: String, game: Game): CommandResult {
        val command = input.trim().substringBefore(' ').lowercase()
        val argument = input.trim().substringAfter(' ', missingDelimiterValue = "").trim()
        when (command) {
            "/help" -> help()
            "/state" -> state(game)
            "/engine" -> engine(game, argument.ifEmpty { null })
            "/lawyer" -> lawyer(argument.ifEmpty { null })
            "/language" -> language(game, argument.ifEmpty { null })
            "/stats" -> stats()
            "/trace" -> trace(argument.ifEmpty { null })
            "/new" -> return new(argument)
            "/load" -> return load(argument.ifEmpty { null })
            "/quit", "/exit" -> return CommandResult.Quit
            else -> terminal.println(red(text.unknownCommand(command.safeForTerminal())))
        }
        return CommandResult.Continue
    }

    /** The Forge: a workflow of LLM calls generates, checks and saves a new adventure. */
    private fun new(theme: String): CommandResult {
        val clean = theme.safeForTerminal().trim()
        if (clean.isEmpty() || clean.length > AdventureForge.MAX_THEME) {
            terminal.println(red(text.newUsage(AdventureForge.MAX_THEME)))
            return CommandResult.Continue
        }
        terminal.println(gray(text.forging(clean)))
        val outcome = try {
            forge.forge(clean, ui.current) // a new adventure takes the menus' language
        } catch (e: RuntimeException) { // a bug or an unexpected SDK error must not end the session
            terminal.println(red(text.forgeInternalError(e.javaClass.simpleName, e.message?.safeForTerminal())))
            terminal.println(gray(text.stillInCurrentAdventure))
            return CommandResult.Continue
        }
        return when (outcome) {
            is ForgeOutcome.Failed -> {
                terminal.println(red(text.forgeFailed(outcome.step, outcome.reason.safeForTerminal())))
                outcome.errors.take(MAX_ERRORS_SHOWN).forEach { terminal.println(red("  - ${it.safeForTerminal()}")) }
                terminal.println(gray(text.stillInCurrentAdventure))
                CommandResult.Continue
            }
            is ForgeOutcome.Forged -> {
                if (!outcome.passed) terminal.println(yellow(text.criticNeverPassed))
                val name = try {
                    adventures.save(clean, outcome.doc).also { terminal.println(green(text.saved(adventuresDir.resolve("$it.json"), it))) }
                } catch (e: IOException) {
                    terminal.println(red(text.couldNotSave(e.javaClass.simpleName)))
                    "unsaved"
                }
                CommandResult.StartGame(outcome.world, name)
            }
        }
    }

    /** Files are untrusted (hand-edited, copied): mapped and validated like the Forge's own output. */
    private fun load(name: String?): CommandResult {
        if (name == null) {
            terminal.println(text.adventuresIn(adventuresDir, adventures.list()))
            terminal.println(gray(text.builtIn(SAMPLE, SampleWorld.world(ui.current).title)))
            return CommandResult.Continue
        }
        if (name == SAMPLE) return CommandResult.StartGame(SampleWorld.world(ui.current), SAMPLE)
        val doc = when (val loaded = adventures.load(name)) {
            is LoadResult.Loaded -> loaded.doc
            is LoadResult.NotFound -> return refuse(text.noAdventureNamed(name))
            is LoadResult.InvalidSlug -> return refuse(text.invalidAdventureName)
            is LoadResult.Corrupt -> return refuse(text.cannotRead(name, loaded.reason))
        }
        val world = when (val mapped = doc.toWorld()) {
            is DocMapping.Invalid -> return refuse(text.notValidAdventure(name), mapped.errors)
            is DocMapping.Mapped -> mapped.world
        }
        val defects = validatePlayable(world)
        if (defects.isNotEmpty()) return refuse(text.notPlayable(name), defects.map { it.message })
        val written = doc.language?.let(Language::fromCode) ?: Language.EN
        if (written != ui.current) terminal.println(yellow(text.writtenIn(text.languageName(written), text.languageName(ui.current))))
        return CommandResult.StartGame(world, name)
    }

    private fun refuse(message: String, errors: List<String> = emptyList()): CommandResult {
        terminal.println(red(message.safeForTerminal()))
        errors.take(MAX_ERRORS_SHOWN).forEach { terminal.println(red("  - ${it.safeForTerminal()}")) }
        return CommandResult.Continue
    }

    fun help() {
        terminal.println(text.help)
    }

    private fun state(game: Game) {
        val state = game.session.state
        val world = state.world
        val here = state.currentLocation
        val quest = when {
            state.isQuestComplete -> green(text.questStatusComplete)
            state.player.isDead -> red(text.questStatusFailed)
            else -> yellow(text.questStatusInProgress)
        }
        fun items(ids: Collection<ItemId>) = ids.joinToString { "${world.items.getValue(it).name.safeForTerminal()} ($it)" }.ifEmpty { "-" }
        fun npcs(ids: Collection<NpcId>) = ids.joinToString { "${world.npcs.getValue(it).name.safeForTerminal()} ($it)" }.ifEmpty { "-" }
        val labels = text.stateLabels
        fun line(label: String, value: String) = terminal.println(label.padEnd(labels.width) + value)
        terminal.println(bold(text.stateTitle(world.title.safeForTerminal(), game.turns)))
        line(labels.quest, "${world.goal.description.safeForTerminal()} [$quest]")
        line(labels.location, "${here.name.safeForTerminal()} (${here.id})")
        line(labels.exits, here.exits.joinToString { "${it.to}${if (it.locked) " ${text.lockedExit}" else ""}" })
        line(labels.items, items(here.items))
        line(labels.npcs, npcs(here.npcs))
        line(labels.player, text.hp(state.player.hp, state.player.maxHp))
        line(labels.inventory, items(state.player.inventory))
        line(labels.flags, state.flags.entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "-" }.safeForTerminal())
        terminal.println(gray(text.engineLine(game.engineName, text.languageName(game.session.language), game.session.conversation.messages.size)))
    }

    private fun stats() {
        fun Totals.row(name: String) = listOf(
            name, llmCalls.toString(), fmt(usage.totalInputTokens), fmt(usage.cacheReadInputTokens), fmt(usage.cacheCreationInputTokens),
            fmt(usage.outputTokens), money(costUsd) + if (unpricedCalls > 0) text.unpriced(unpricedCalls) else "",
            "$toolCalls ($toolErrors)", aborts.toString(),
        )
        val session = meter.session
        terminal.println(
            table {
                borderType = BorderType.ASCII // renders the same in every console code page
                header { row(*text.statsHeaders.toTypedArray()) }
                body { meter.byComponent.forEach { (name, totals) -> row(*totals.row(name).toTypedArray()) } }
                footer { row(*session.row(text.statsSessionRow).toTypedArray()) }
            },
        )
        val used = budget.usedTokens()
        terminal.println(text.tokenBudget(fmt(used), fmt(budget.limit), String.format(Locale.ROOT, "%.1f", 100.0 * used / budget.limit)))
        terminal.println(gray(text.pricingNote))
        routing()
        terminal.println(gray(text.traceFile(traceFile)))
    }

    private fun trace(level: String?) {
        if (level == null) {
            terminal.println(text.traceLevel(terminalTracer.level.name.lowercase()))
            return
        }
        val parsed = TraceLevel.entries.firstOrNull { it.name.equals(level, ignoreCase = true) }
        if (parsed == null) {
            terminal.println(red(text.traceUsage))
        } else {
            terminalTracer.level = parsed
            terminal.println(gray(text.traceLevel(parsed.name.lowercase())))
        }
    }

    private fun engine(game: Game, name: String?) {
        if (name == null) {
            terminal.println(text.engineStatus(game.engineName, Game.ENGINES))
            return
        }
        if (!game.switchTo(name.lowercase())) {
            terminal.println(red(text.engineUsage))
            return
        }
        terminal.println(gray(text.engineSwitched(game.engineName)))
    }

    private fun lawyer(setting: String?) {
        when (setting?.lowercase()) {
            null -> Unit
            "on" -> pipeline.lawyerMode = LawyerMode.CORRECT
            "off" -> pipeline.lawyerMode = LawyerMode.OFF
            else -> {
                terminal.println(red(text.lawyerUsage))
                return
            }
        }
        terminal.println(gray(text.lawyerStatus(on = pipeline.lawyerMode != LawyerMode.OFF)))
    }

    /** The menus switch at once; the current story keeps its language, a new adventure takes the new one. */
    private fun language(game: Game, code: String?) {
        val story = game.session.language
        if (code == null) {
            terminal.println(text.languageStatus(text.languageName(ui.current), text.languageName(story)))
            return
        }
        val chosen = Language.fromCode(code)
        if (chosen == null) {
            terminal.println(red(text.languageUsage))
            return
        }
        ui.current = chosen
        terminal.println(gray(text.languageSwitched(text.languageName(chosen))))
        if (story != chosen) terminal.println(yellow(text.storyStaysIn(text.languageName(story), text.languageName(chosen))))
    }

    /** What the router saved: inputs answered without an engine turn, priced at the average engine turn. */
    private fun routing() {
        val routes = meter.routes
        if (routes.isNotEmpty()) {
            val total = routes.values.sum()
            val avoided = total - (routes["ACTION"] ?: 0)
            val components = meter.byComponent
            val engineCost = components.filterKeys { it == "gm" || it.startsWith("engine.") }.values.sumOf { it.costUsd }
            val routerCost = components["router"]?.costUsd ?: 0.0
            val perTurn = if (meter.turnsPlayed > 0) engineCost / meter.turnsPlayed else null
            val savings = perTurn?.let { text.routerSavings(money(it * avoided), money(it), money(routerCost)) } ?: ""
            terminal.println(text.routerSummary(total, routes.entries.joinToString { "${it.key} ${it.value}" }, avoided, savings))
        }
        if (meter.lawyerChecks > 0) {
            terminal.println(text.lawyerSummary(meter.lawyerChecks, meter.lawyerMismatches))
        }
    }

    private companion object {
        const val SAMPLE = "sample"
        const val MAX_ERRORS_SHOWN = 8
    }
}
