package dungeonloop.i18n

import dungeonloop.cli.DungeonProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource

class LanguageTest {

    @Test
    fun `English adds nothing to the prompts, so English prompts stay as they were`() {
        assertThat(Language.EN.promptRule).isEmpty()
    }

    @Test
    fun `French asks for French text addressed with vous, names and ids kept as given`() {
        val rule = Language.FR.promptRule
        assertThat(rule).contains("in French", "« vous »", "exactly as given", "snake_case", "never copy an English sentence")
    }

    @Test
    fun `codes parse in any case, unknown codes do not`() {
        assertThat(Language.fromCode("fr")).isEqualTo(Language.FR)
        assertThat(Language.fromCode("EN")).isEqualTo(Language.EN)
        assertThat(Language.fromCode("de")).isNull()
    }

    @Test
    fun `dungeon language binds from the configuration and defaults to English`() {
        fun bind(values: Map<String, String>) =
            Binder(MapConfigurationPropertySource(values)).bindOrCreate("dungeon", DungeonProperties::class.java)

        assertThat(bind(mapOf("dungeon.language" to "fr")).language).isEqualTo(Language.FR)
        assertThat(bind(emptyMap()).language).isEqualTo(Language.EN)
    }
}
