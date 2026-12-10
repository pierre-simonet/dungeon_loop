package dungeonloop.cli

import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.PriceTable
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import java.nio.file.Path

/** Phase 3 through the REPL: router -> engine (agent or workflow) -> rules lawyer, with a routed fake model. */
class CombinedPlayTest {

    @TempDir
    lateinit var dir: Path

    private fun run(vararg lines: String, answer: (LlmRequest) -> LlmResponse): String {
        val recorder = TerminalRecorder(width = 300).apply { inputLines = lines.toMutableList() }
        val terminal = Terminal(terminalInterface = recorder)
        val meter = UsageMeter()
        val terminalTracer = TerminalTracer(terminal, meter)
        val jsonl = JsonlTracer(dir.resolve("session.jsonl"))
        val tracer = FanOutTracer(listOf(meter, terminalTracer, jsonl))
        val repl = Repl(
            terminal, tracer, terminalTracer, jsonl, meter,
            llm = TracingLlmClient(RoutingLlmClient(answer), tracer, PriceTable(emptyMap())),
            anthropic = AnthropicLlmClient(client = null),
            props = DungeonProperties(diceSeed = 1),
        )
        jsonl.use { repl.run(DefaultApplicationArguments()) }
        return recorder.output()
    }

    @Test
    fun `a META question is answered by the router and counted as a saved engine turn`() {
        val out = run("What am I carrying?", "/stats", "/quit") { request ->
            when (request.caller.component) {
                "router" -> Scripted.json("""{"route":"META","reason":"inventory","reply":"Your hands are empty."}""")
                else -> error("no engine call expected: ${request.caller}")
            }
        }

        assertThat(out).contains("Your hands are empty.", "(meta: answered by the router, no Game Master turn)")
        assertThat(out).contains("Router: 1 input(s), META 1. 1 engine turn(s) avoided")
    }

    @Test
    fun `the workflow engine plays a turn, the rules lawyer checks it`() {
        val out = run("/engine workflow", "I take the lantern", "/state", "/stats", "/quit") { request ->
            Scripted.json(
                when (request.caller.component) {
                    "router" -> """{"route":"ACTION","reason":"the character acts","reply":""}"""
                    "engine.classify" -> """{"intent":"take","target":"lantern","needs_roll":false,"difficulty":0,"reason":"pick up"}"""
                    "engine.resolve" -> """{"actions":[{"type":"take","item_id":"lantern"}],"summary":"takes the lantern"}"""
                    "engine.narrate" -> "You lift the lantern; its flame steadies."
                    "lawyer" -> """{"consistent":true,"issues":[]}"""
                    else -> error("unexpected ${request.caller}")
                },
            )
        }

        assertThat(out).contains("Engine: workflow.", "You lift the lantern; its flame steadies.")
        assertThat(out).contains("+ lawyer [lawyer] the narration matches the state changes")
        assertThat(out).contains("Inventory: Lantern (lantern)", "after turn 1", "Engine: workflow |")
        assertThat(out).contains("Rules lawyer: 1 check(s), 0 mismatch(es).")
    }

    @Test
    fun `the lawyer can be switched off, and an unknown engine is refused`() {
        val out = run("/lawyer off", "/lawyer", "/engine robot", "/quit") { error("no call expected") }

        assertThat(out).contains("Rules lawyer: off", "Usage: /engine agent|workflow")
    }
}
