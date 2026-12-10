package dungeonloop.cli

import dungeonloop.i18n.Language
import java.nio.file.Path

object EnglishMessages : Messages {
    override fun languageName(language: Language) = when (language) {
        Language.EN -> "English"
        Language.FR -> "French"
    }

    // ---- REPL ------------------------------------------------------------------------------------
    override fun questLine(goal: String) = "Quest: $goal"
    override fun noApiKey(variable: String, file: Path) = "No API key: set $variable or put it in $file."
    override val noApiKeyEffect = "Commands work, but the Game Master cannot answer."
    override fun introHint(engine: String, traceFile: Path) = "Engine: $engine (/engine to switch). Type /help for commands. Trace: $traceFile"
    override fun internalError(type: String, message: String?) = "Internal error: $type: $message"
    override fun routerAnswered(route: String) = "($route: answered by the router, no Game Master turn)"
    override fun turnAborted(reason: String) = "[turn aborted: $reason]"
    override val narrationCorrected = "(narration corrected after the rules lawyer's check)"
    override val questComplete = "*** QUEST COMPLETE ***"
    override val youDied = "*** YOU DIED ***"
    override val adventureOver = "The adventure is over. /state to review it, /quit to leave."
    override fun farewell(traceFile: Path) = "Trace saved to $traceFile. Farewell!"

    // ---- commands --------------------------------------------------------------------------------
    override val help = """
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
        |  /engine [agent|workflow]   which Game Master plays: the agent loop or the workflow (state is shared)
        |  /lawyer [on|off]           the rules lawyer: check each narration against the state changes
        |  /language [en|fr]          the language: menus at once, the story from the next adventure
        |  /quit                      leave (also: quit, exit)
        """.trimMargin()

    override fun unknownCommand(command: String) = "Unknown command '$command'. Type /help."

    override fun newUsage(maxTheme: Int) = "Usage: /new <theme>, 1 to $maxTheme characters. Example: /new haunted lighthouse"
    override fun forging(theme: String) = "Forging an adventure about \"$theme\": a fixed sequence of LLM calls, watch the trace..."
    override fun forgeInternalError(type: String, message: String?) = "Internal error in the Forge: $type: $message"
    override val stillInCurrentAdventure = "You are still in the current adventure."
    override fun forgeFailed(step: String, reason: String) = "The Forge failed at '$step': $reason"
    override val criticNeverPassed = "The critic never reached the pass score: the best version is kept."
    override fun saved(file: Path, name: String) = "Saved: $file (/load $name)"
    override fun couldNotSave(type: String) = "Could not save the adventure ($type); playing it anyway."

    override fun adventuresIn(dir: Path, names: List<String>) =
        "Adventures in $dir: ${names.joinToString().ifEmpty { "none yet (/new <theme>)" }}"
    override fun builtIn(name: String, title: String) = "Built in: $name ($title). Usage: /load <name>"
    override fun noAdventureNamed(name: String) = "No adventure named '$name'. /load lists them."
    override val invalidAdventureName = "Invalid name: use one listed by /load (lowercase letters, digits and dashes)."
    override fun cannotRead(name: String, reason: String) = "Cannot read '$name': $reason"
    override fun notValidAdventure(name: String) = "'$name' is not a valid adventure"
    override fun notPlayable(name: String) = "'$name' is not playable"
    override fun writtenIn(written: String, menus: String) =
        "This adventure was written in $written: the narration will be in $menus, but place, item and character names stay as written."

    override val stateLabels = StateLabels(
        quest = "Quest:",
        location = "Location:",
        exits = "  Exits:",
        items = "  Items:",
        npcs = "  NPCs:",
        player = "Player:",
        inventory = "Inventory:",
        flags = "Flags:",
    )
    override fun stateTitle(title: String, turns: Int) = "$title - after turn $turns"
    override val questStatusComplete = "COMPLETE"
    override val questStatusFailed = "FAILED (player dead)"
    override val questStatusInProgress = "in progress"
    override val lockedExit = "[locked]"
    override fun hp(hp: Int, maxHp: Int) = "HP $hp/$maxHp"
    override fun engineLine(engine: String, story: String, messages: Int) =
        "Engine: $engine | story: $story | agent GM conversation: $messages messages"

    override val statsHeaders = listOf("component", "calls", "input", "cache rd", "cache wr", "output", "cost", "tools (err)", "aborts")
    override val statsSessionRow = "session"
    override fun unpriced(calls: Int) = " (+$calls unpriced)"
    override fun tokenBudget(used: String, limit: String, percent: String) = "Session token budget: $used / $limit ($percent%)"
    override val pricingNote = "Estimated from dungeon.pricing in application.yml. \"input\" is the total: it includes cache rd and cache wr."
    override fun traceFile(path: Path) = "Trace file: $path"
    override fun routerSavings(saved: String, perTurn: String, routerCost: String) =
        ": about $saved saved at the average engine turn cost of $perTurn, for $routerCost of router calls"
    override fun routerSummary(inputs: Int, routes: String, avoided: Int, savings: String) =
        "Router: $inputs input(s), $routes. $avoided engine turn(s) avoided$savings."
    override fun lawyerSummary(checks: Int, mismatches: Int) = "Rules lawyer: $checks check(s), $mismatches mismatch(es)."

    override fun traceLevel(level: String) = "Trace level: $level"
    override val traceUsage = "Usage: /trace off|summary|full"
    override fun engineStatus(engine: String, available: List<String>) = "Engine: $engine (available: ${available.joinToString()})"
    override val engineUsage = "Usage: /engine agent|workflow"
    override fun engineSwitched(engine: String) =
        "Engine: $engine. The game state is shared; each engine keeps its own memory of past turns."
    override fun lawyerStatus(on: Boolean) = "Rules lawyer: ${if (on) "on (a mismatch is sent back to the engine once)" else "off"}"
    override val lawyerUsage = "Usage: /lawyer on|off"

    override fun languageStatus(menus: String, story: String) = "Menus in $menus; the current story is in $story."
    override fun languageSwitched(menus: String) = "Menus in $menus."
    override fun storyStaysIn(story: String, menus: String) =
        "The current adventure continues in $story. To play in $menus: /load sample, /new <theme> or /load <name>."
    override val languageUsage = "Usage: /language en|fr"
}
