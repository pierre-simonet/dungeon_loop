package dungeonloop.cli

import dungeonloop.i18n.Language

/**
 * The menus' language, shared by the REPL and its commands; /language changes it at once
 * (same pattern as TurnPipeline.lawyerMode). A game's story keeps the language it started with.
 */
class UiLanguage(@Volatile var current: Language) {
    val messages: Messages get() = current.messages()
}
