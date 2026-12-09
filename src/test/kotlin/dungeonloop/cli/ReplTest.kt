package dungeonloop.cli

import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.llm.Scripted.use
import dungeonloop.llm.ScriptedLlmClient
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.PriceTable
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import java.nio.file.Files
import java.nio.file.Path

/** End to end through the REPL, with a scripted model instead of the API. */
class ReplTest {

    @Test
    fun `plays a turn, answers commands and quits`(@TempDir dir: Path) {
        val recorder = TerminalRecorder(width = 300).apply {
            inputLines = mutableListOf("I take the lantern", "/state", "/stats", "/trace off", "/quit", "never read")
        }
        val terminal = Terminal(terminalInterface = recorder)
        val meter = UsageMeter()
        val terminalTracer = TerminalTracer(terminal, meter)
        val jsonl = JsonlTracer(dir.resolve("session.jsonl"))
        val tracer = FanOutTracer(listOf(meter, terminalTracer, jsonl))
        val model = ScriptedLlmClient(
            Scripted.toolCalls(use("t1", "take_item", buildJsonObject { put("item_id", "lantern") })),
            Scripted.endTurn("You lift the lantern; its flame steadies."),
        )
        val repl = Repl(
            terminal, tracer, terminalTracer, jsonl, meter,
            llm = TracingLlmClient(model, tracer, PriceTable(emptyMap())),
            anthropic = AnthropicLlmClient(client = null),
            props = DungeonProperties(diceSeed = 1),
        )

        jsonl.use { repl.run(DefaultApplicationArguments()) }

        val out = recorder.output()
        assertThat(out).contains("The Moonstone of Brackenford", "No API key: set ANTHROPIC_API_KEY")
        assertThat(out).contains(">> take_item {\"item_id\":\"lantern\"}", "* state: item_taken lantern")
        assertThat(out).contains("You lift the lantern; its flame steadies.")
        assertThat(out).contains("Inventory: Lantern (lantern)") // /state
        assertThat(out).contains("| component", "Session token budget") // /stats
        assertThat(out).contains("Farewell")
        assertThat(recorder.inputLines).containsExactly("never read")
        assertThat(model.remaining).isZero()
        assertThat(Files.readAllLines(jsonl.path)).anySatisfy { assertThat(it).contains("\"type\":\"llm_call\"") }
    }
}
