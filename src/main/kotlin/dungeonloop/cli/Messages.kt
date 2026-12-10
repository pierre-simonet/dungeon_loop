package dungeonloop.cli

import dungeonloop.i18n.Language
import java.nio.file.Path

/**
 * Everything the REPL and its commands print, in one language. Plain text: colours and styles stay at the
 * call sites. Technical details (exception text, validation errors, abort reasons) come in as parameters and
 * stay as they are. The bench and the trace are developer views and stay in English.
 */
interface Messages {
    /** The language's own name in this language, e.g. "English", "anglais". */
    fun languageName(language: Language): String

    // ---- REPL ------------------------------------------------------------------------------------
    fun questLine(goal: String): String
    fun noApiKey(variable: String, file: Path): String
    val noApiKeyEffect: String
    fun introHint(engine: String, traceFile: Path): String
    fun internalError(type: String, message: String?): String
    fun routerAnswered(route: String): String
    fun turnAborted(reason: String): String
    val narrationCorrected: String
    val questComplete: String
    val youDied: String
    val adventureOver: String
    fun farewell(traceFile: Path): String

    // ---- commands --------------------------------------------------------------------------------
    val help: String
    fun unknownCommand(command: String): String

    fun newUsage(maxTheme: Int): String
    fun forging(theme: String): String
    fun forgeInternalError(type: String, message: String?): String
    val stillInCurrentAdventure: String
    fun forgeFailed(step: String, reason: String): String
    val criticNeverPassed: String
    fun saved(file: Path, name: String): String
    fun couldNotSave(type: String): String

    fun adventuresIn(dir: Path, names: List<String>): String
    fun builtIn(name: String, title: String): String
    fun noAdventureNamed(name: String): String
    val invalidAdventureName: String
    fun cannotRead(name: String, reason: String): String
    fun notValidAdventure(name: String): String
    fun notPlayable(name: String): String
    fun writtenIn(written: String, menus: String): String

    /** /state: the labels are padded to the longest one at the call site. */
    val stateLabels: StateLabels
    fun stateTitle(title: String, turns: Int): String
    val questStatusComplete: String
    val questStatusFailed: String
    val questStatusInProgress: String
    val lockedExit: String
    fun hp(hp: Int, maxHp: Int): String
    fun engineLine(engine: String, story: String, messages: Int): String

    /** /stats: the table's header row and its total row. */
    val statsHeaders: List<String>
    val statsSessionRow: String
    fun unpriced(calls: Int): String
    fun tokenBudget(used: String, limit: String, percent: String): String
    val pricingNote: String
    fun traceFile(path: Path): String
    fun routerSavings(saved: String, perTurn: String, routerCost: String): String
    fun routerSummary(inputs: Int, routes: String, avoided: Int, savings: String): String
    fun lawyerSummary(checks: Int, mismatches: Int): String

    fun traceLevel(level: String): String
    val traceUsage: String
    fun engineStatus(engine: String, available: List<String>): String
    val engineUsage: String
    fun engineSwitched(engine: String): String
    fun lawyerStatus(on: Boolean): String
    val lawyerUsage: String

    /** /language: [menus] and [story] are language names from [languageName]. */
    fun languageStatus(menus: String, story: String): String
    fun languageSwitched(menus: String): String
    fun storyStaysIn(story: String, menus: String): String
    val languageUsage: String
}

/** The /state line labels, e.g. "Quest:", "  Exits:" (sub-labels start with two spaces). */
data class StateLabels(
    val quest: String,
    val location: String,
    val exits: String,
    val items: String,
    val npcs: String,
    val player: String,
    val inventory: String,
    val flags: String,
) {
    /** The column where values start: the longest label plus one space. */
    val width: Int get() = listOf(quest, location, exits, items, npcs, player, inventory, flags).maxOf { it.length } + 1
}

fun Language.messages(): Messages = when (this) {
    Language.EN -> EnglishMessages
    Language.FR -> FrenchMessages
}
