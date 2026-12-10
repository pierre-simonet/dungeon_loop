package dungeonloop.i18n

/**
 * The language the player reads: the story (chosen when an adventure starts) and the menus.
 * The AI's instructions stay in English; [promptRule] is the one line that makes it write for the player
 * in this language. English adds nothing, so English prompts (and their cache entries) stay unchanged.
 */
enum class Language(val code: String, val promptRule: String) {
    EN("en", ""),
    FR(
        "fr",
        "Language: write everything the player reads in French, addressing the player as « vous » " +
            "(narration, replies, and any title, name, description, persona or fact you create). " +
            "Names that already exist in the game data (places, items, characters) are used exactly as given. " +
            "Ids, JSON keys and tool arguments stay exactly as given; an id you create is lowercase ASCII snake_case without accents. " +
            "Facts and tool results may be in English: translate them, never copy an English sentence.",
    ),
    ;

    /** [prompt] followed by this language's rule; English returns [prompt] unchanged. */
    fun appendTo(prompt: String): String = if (promptRule.isEmpty()) prompt else "$prompt\n\n$promptRule"

    companion object {
        fun fromCode(code: String): Language? = entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }
    }
}
