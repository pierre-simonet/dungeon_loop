package dungeonloop.cli

import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import dungeonloop.adventure.AdventureRepository
import dungeonloop.i18n.Language
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.PriceTable
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import dungeonloop.workflow.forge.ForgeFixtures
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import java.nio.file.Path

/** dungeon.language and /language, end to end through the REPL (no LLM call). */
class LanguageCommandsTest {

    @TempDir
    lateinit var dir: Path

    private fun run(vararg lines: String, language: Language = Language.EN): String {
        val recorder = TerminalRecorder(width = 300).apply { inputLines = lines.toMutableList() }
        val terminal = Terminal(terminalInterface = recorder)
        val meter = UsageMeter()
        val terminalTracer = TerminalTracer(terminal, meter)
        val jsonl = JsonlTracer(dir.resolve("session.jsonl"))
        val tracer = FanOutTracer(listOf(meter, terminalTracer, jsonl))
        val repl = Repl(
            terminal, tracer, terminalTracer, jsonl, meter,
            llm = TracingLlmClient(RoutingLlmClient { error("no LLM call expected: ${it.caller}") }, tracer, PriceTable(emptyMap())),
            anthropic = AnthropicLlmClient(client = null),
            props = DungeonProperties(
                diceSeed = 1,
                forge = DungeonProperties.Forge(dir = dir.resolve("adventures").toString()),
                router = DungeonProperties.Routing(enabled = false),
                lawyer = DungeonProperties.Lawyer(enabled = false),
                language = language,
            ),
        )
        jsonl.use { repl.run(DefaultApplicationArguments()) }
        return recorder.output()
    }

    @Test
    fun `with dungeon language fr the game starts in French, story and menus`() {
        val out = run("/state", "/quit", language = Language.FR)

        assertThat(out).contains("=== La Pierre de Lune de Brackenford ===", "Quête : Rapporter la Pierre de Lune")
        assertThat(out).contains("Tapez /help", "Inventaire :", "histoire : français", "Adieu !")
    }

    @Test
    fun `language without an argument shows the menus and the story languages`() {
        assertThat(run("/language", "/quit")).contains("Menus in English; the current story is in English.")
    }

    @Test
    fun `language fr switches the menus at once and says how to start a French story`() {
        val out = run("/language fr", "/help", "/state", "/quit")

        assertThat(out).contains("Menus en français.", "L'aventure en cours continue en anglais.", "/load sample")
        assertThat(out).contains("Commandes :", "/language [en|fr]")
        // The current story stays English: same world, same quest.
        assertThat(out).contains("Quête :", "Bring the Moonstone back", "histoire : anglais")
    }

    @Test
    fun `after language fr, load sample starts the French Moonstone`() {
        val out = run("/language fr", "/load sample", "/state", "/quit")

        assertThat(out).contains("=== La Pierre de Lune de Brackenford ===", "Lieu :", "Place de Brackenford (village_green)")
        assertThat(out).contains("histoire : français")
    }

    @Test
    fun `switching to the story's own language needs no hint`() {
        val out = run("/language en", "/quit")

        assertThat(out).contains("Menus in English.").doesNotContain("continues in")
    }

    @Test
    fun `an unknown language gives the usage line`() {
        assertThat(run("/language de", "/quit")).contains("Usage: /language en|fr")
    }

    @Test
    fun `loading an adventure written in another language says the names stay as written`() {
        val repository = AdventureRepository(dir.resolve("adventures"))
        repository.save("drowned lamp", ForgeFixtures.adventure) // written before languages existed: English
        repository.save("phare", ForgeFixtures.adventure.copy(language = "fr"))

        assertThat(run("/language fr", "/load drowned-lamp", "/quit"))
            .contains("Cette aventure a été écrite en anglais : la narration sera en français")
        assertThat(run("/load phare", "/quit")).contains("This adventure was written in French: the narration will be in English")
        assertThat(run("/load drowned-lamp", "/quit")).doesNotContain("was written in")
    }

    @Test
    fun `the French help lists the same commands as the English one`() {
        fun commands(help: String) = Regex("""^\s+(/\w+)""", RegexOption.MULTILINE).findAll(help).map { it.groupValues[1] }.toList()

        assertThat(commands(FrenchMessages.help)).isEqualTo(commands(EnglishMessages.help)).contains("/language")
    }
}
