package dungeonloop.cli

import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import dungeonloop.adventure.AdventureJson
import dungeonloop.adventure.AdventureRepository
import dungeonloop.adventure.ItemDoc
import dungeonloop.i18n.Language
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.PriceTable
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import dungeonloop.workflow.forge.ForgeFixtures
import dungeonloop.workflow.forge.ForgeFixtures.encode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import java.nio.file.Files
import java.nio.file.Path

/** /new and /load, end to end through the REPL, with a routed fake model instead of the API. */
class AdventureCommandsTest {

    @TempDir
    lateinit var dir: Path

    private val adventures get() = dir.resolve("adventures")

    private fun run(vararg lines: String, model: LlmClient = RoutingLlmClient { error("no LLM call expected: ${it.caller}") }): String {
        val recorder = TerminalRecorder(width = 300).apply { inputLines = lines.toMutableList() }
        val terminal = Terminal(terminalInterface = recorder)
        val meter = UsageMeter()
        val terminalTracer = TerminalTracer(terminal, meter)
        val jsonl = JsonlTracer(dir.resolve("session.jsonl"))
        val tracer = FanOutTracer(listOf(meter, terminalTracer, jsonl))
        val repl = Repl(
            terminal, tracer, terminalTracer, jsonl, meter,
            llm = TracingLlmClient(model, tracer, PriceTable(emptyMap())),
            anthropic = AnthropicLlmClient(client = null),
            props = DungeonProperties(
                diceSeed = 1,
                forge = DungeonProperties.Forge(dir = adventures.toString()),
                router = DungeonProperties.Routing(enabled = false),
                lawyer = DungeonProperties.Lawyer(enabled = false),
            ),
        )
        jsonl.use { repl.run(DefaultApplicationArguments()) }
        return recorder.output()
    }

    private fun save(name: String, text: String) {
        Files.createDirectories(adventures)
        Files.writeString(adventures.resolve("$name.json"), text)
    }

    @Test
    fun `load without a name lists the saved adventures and the built-in one`() {
        AdventureRepository(adventures).save("drowned lamp", ForgeFixtures.adventure)

        val out = run("/load", "/quit")

        assertThat(out).contains("drowned-lamp", "Built in: sample")
    }

    @Test
    fun `load starts a new game on a saved adventure`() {
        AdventureRepository(adventures).save("drowned lamp", ForgeFixtures.adventure)

        val out = run("/load drowned-lamp", "/state", "/quit")

        assertThat(out).contains("=== The Drowned Lamp ===", "Quest: Bring the lens to the lamp room.")
        assertThat(out).contains("Location:  dock (dock)")
    }

    @Test
    fun `load refuses names that try to leave the adventures folder`() {
        val out = run("/load ../session", "/load C:\\Windows\\win", "/state", "/quit")

        assertThat(out).contains("Invalid name").doesNotContain("=== The Drowned Lamp ===")
        assertThat(out).contains("The Moonstone of Brackenford - after turn 0") // still the current game
    }

    @Test
    fun `load refuses a tampered file that breaks the rules`() {
        // The key sits behind the door it opens: the domain's solvability check rejects it.
        val keyInVault = ForgeFixtures.adventure.copy(
            items = ForgeFixtures.adventure.items.map { if (it.id == "brass_key") it.copy(location = "vault") else it },
        )
        save("tampered", AdventureJson.encode(keyInVault))

        val out = run("/load tampered", "/quit")

        assertThat(out).contains("'tampered' is not playable", "cannot be reached")
        assertThat(out).doesNotContain("=== The Drowned Lamp ===")
    }

    @Test
    fun `load refuses control characters hidden in a file`() {
        save("escape", AdventureJson.encode(ForgeFixtures.adventure.copy(title = "Evil \u001B[2J title")))

        val out = run("/load escape", "/quit")

        assertThat(out).contains("'escape' is not playable").doesNotContain("\u001B[2J")
    }

    @Test
    fun `load sample goes back to the built-in adventure`() {
        AdventureRepository(adventures).save("drowned lamp", ForgeFixtures.adventure)

        val out = run("/load drowned-lamp", "/load sample", "/state", "/quit")

        assertThat(out).contains("The Moonstone of Brackenford - after turn 0")
    }

    @Test
    fun `new forges, saves and starts the adventure`() {
        val model = RoutingLlmClient { request -> Scripted.endTurn(answer(request)) }

        val out = run("/new haunted lighthouse", "/state", "/quit", model = model)

        assertThat(out).contains("forge: haunted lighthouse", "=== The Drowned Lamp ===", "Saved:")
        assertThat(Files.exists(adventures.resolve("haunted-lighthouse.json"))).isTrue()
        assertThat(out).contains("The Drowned Lamp - after turn 0")
    }

    @Test
    fun `after language fr, new forges a French adventure and plays it in French`() {
        val model = RoutingLlmClient { request -> Scripted.endTurn(answer(request)) }

        val out = run("/language fr", "/new phare hanté", "/state", "/quit", model = model)

        assertThat(model.requests.first { it.caller.component == "forge.premise" }.system).endsWith(Language.FR.promptRule)
        assertThat(Files.readString(adventures.resolve("phare-hante.json"))).contains("\"language\": \"fr\"")
        assertThat(out).contains("histoire : français")
    }

    @Test
    fun `a failed forge keeps the current game`() {
        val noItems = ForgeFixtures.placement.copy(items = emptyList<ItemDoc>())
        val model = RoutingLlmClient { request ->
            Scripted.endTurn(if (request.caller.component == "forge.placement") encode(noItems) else answer(request))
        }

        val out = run("/new haunted lighthouse", "/state", "/quit", model = model)

        assertThat(out).contains("The Forge failed at 'placement'", "You are still in the current adventure.")
        assertThat(out).contains("The Moonstone of Brackenford - after turn 0")
        assertThat(Files.exists(adventures)).isFalse()
    }

    @Test
    fun `an unexpected exception in the Forge keeps the session and the current game`() {
        val model = RoutingLlmClient { request ->
            check(request.caller.component != "forge.map") { "unknown content block" }
            Scripted.endTurn(answer(request))
        }

        val out = run("/new haunted lighthouse", "/state", "/quit", model = model)

        assertThat(out).contains("Internal error in the Forge: IllegalStateException: unknown content block")
        assertThat(out).contains("The Moonstone of Brackenford - after turn 0", "Farewell")
    }

    private fun answer(request: LlmRequest): String = when (request.caller.component) {
        "forge.premise" -> encode(ForgeFixtures.premise)
        "forge.map" -> encode(ForgeFixtures.map)
        "forge.placement" -> encode(ForgeFixtures.placement)
        "forge.persona" -> encode(ForgeFixtures.persona(request.caller.detail!!))
        "forge.critic" -> encode(ForgeFixtures.critic(8))
        else -> error("unexpected caller ${request.caller}")
    }
}
