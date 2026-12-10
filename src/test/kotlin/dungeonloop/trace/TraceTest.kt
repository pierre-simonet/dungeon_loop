package dungeonloop.trace

import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.TerminalRecorder
import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.Message
import dungeonloop.llm.Scripted
import dungeonloop.llm.ScriptedLlmClient
import dungeonloop.llm.StopReason
import dungeonloop.llm.Usage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TraceTest {

    private val gm = CallSite("gm", 1)
    private val request = LlmRequest(gm, "claude-sonnet-5-5", "system", listOf(Message.user("hi")), maxTokens = 100)

    @Nested
    inner class Prices {
        private val table = PriceTable(mapOf("sonnet" to ModelPrice(inputPerMTok = 2.0, outputPerMTok = 10.0)))

        @Test
        fun `prices input and output per million tokens`() {
            assertThat(table.cost("sonnet", Usage(1_000_000, 1_000_000))).isCloseTo(12.0, within(1e-9))
        }

        @Test
        fun `by default cache writes cost 1_25x and cache reads 0_1x the input price`() {
            val usage = Usage(inputTokens = 0, outputTokens = 0, cacheCreationInputTokens = 1_000_000, cacheReadInputTokens = 1_000_000)

            assertThat(table.cost("sonnet", usage)).isCloseTo(2.5 + 0.2, within(1e-9))
        }

        @Test
        fun `an explicit cache read price wins over the default multiplier`() {
            // Sonnet 5.5: cache reads are $0.10/MTok, i.e. 0.05x the $2 input price, not 0.1x.
            val sonnet = PriceTable(mapOf("sonnet" to ModelPrice(inputPerMTok = 2.0, outputPerMTok = 10.0, cacheReadPerMTok = 0.10)))

            assertThat(sonnet.cost("sonnet", Usage(0, 0, cacheReadInputTokens = 1_000_000))).isCloseTo(0.10, within(1e-9))
        }

        @Test
        fun `each cache price falls back on its own default`() {
            val readOnly = PriceTable(mapOf("m" to ModelPrice(inputPerMTok = 2.0, outputPerMTok = 10.0, cacheReadPerMTok = 0.10)))
            val writeOnly = PriceTable(mapOf("m" to ModelPrice(inputPerMTok = 2.0, outputPerMTok = 10.0, cacheWritePerMTok = 4.0)))
            val usage = Usage(inputTokens = 0, outputTokens = 0, cacheCreationInputTokens = 1_000_000, cacheReadInputTokens = 1_000_000)

            assertThat(readOnly.cost("m", usage)).isCloseTo(2.5 + 0.10, within(1e-9)) // write: 1.25 x $2
            assertThat(writeOnly.cost("m", usage)).isCloseTo(4.0 + 0.2, within(1e-9)) // read: 0.1 x $2
        }

        @Test
        fun `unknown models have no price`() {
            assertThat(table.cost("mystery", Usage(10, 10))).isNull()
        }
    }

    @Nested
    inner class Meter {
        @Test
        fun `aggregates per turn, per session and per component`() {
            val meter = UsageMeter()
            val response = Scripted.endTurn("ok", usage = Usage(100, 10))
            val toolUse = Scripted.use("t1", "look_around")

            meter.record(TraceEvent.TurnStarted(1, "look"))
            meter.record(TraceEvent.LlmCallCompleted(gm, request, response, 10, 0.5))
            meter.record(TraceEvent.ToolExecuted(gm, toolUse, ContentBlock.ToolResult("t1", "bad", isError = true)))
            meter.record(TraceEvent.TurnStarted(2, "again"))
            meter.record(TraceEvent.LlmCallCompleted(CallSite("router"), request, response, 10, null))
            meter.record(TraceEvent.LoopAborted(gm, "cap"))

            assertThat(meter.session.llmCalls).isEqualTo(2)
            assertThat(meter.session.usage).isEqualTo(Usage(200, 20))
            assertThat(meter.session.costUsd).isEqualTo(0.5)
            assertThat(meter.session.unpricedCalls).isEqualTo(1)
            assertThat(meter.turn.llmCalls).isEqualTo(1)
            assertThat(meter.turnNumber).isEqualTo(2)
            assertThat(meter.byComponent["gm"]).isEqualTo(
                Totals(llmCalls = 1, usage = Usage(100, 10), costUsd = 0.5, toolCalls = 1, toolErrors = 1, aborts = 1),
            )
            assertThat(meter.byComponent["router"]!!.llmCalls).isEqualTo(1)
        }

        @Test
        fun `a workflow resets the turn totals but keeps the turn number`() {
            val meter = UsageMeter()
            val response = Scripted.endTurn("ok", usage = Usage(100, 10))

            meter.record(TraceEvent.TurnStarted(3, "look"))
            meter.record(TraceEvent.LlmCallCompleted(gm, request, response, 10, 0.5))
            meter.record(TraceEvent.WorkflowStarted("forge", "haunted lighthouse"))
            meter.record(TraceEvent.LlmCallCompleted(CallSite("forge.map", 1), request, response, 10, 0.25))

            assertThat(meter.turnNumber).isEqualTo(3)
            assertThat(meter.turn.llmCalls).isEqualTo(1)
            assertThat(meter.turn.costUsd).isEqualTo(0.25)
            assertThat(meter.session.llmCalls).isEqualTo(2)
        }

        @Test
        fun `components are aggregated without their detail`() {
            val meter = UsageMeter()
            val response = Scripted.endTurn("ok")

            meter.record(TraceEvent.LlmCallCompleted(CallSite("forge.persona", 1, "snikt"), request, response, 10, 0.1))
            meter.record(TraceEvent.LlmCallCompleted(CallSite("forge.persona", 1, "mara"), request, response, 10, 0.1))

            assertThat(meter.byComponent.keys).containsExactly("forge.persona")
            assertThat(meter.byComponent["forge.persona"]!!.llmCalls).isEqualTo(2)
        }
    }

    @Test
    fun `a call site label shows the iteration, then the detail`() {
        assertThat(CallSite("gm").label()).isEqualTo("gm")
        assertThat(CallSite("forge.map", 2).label()).isEqualTo("forge.map#2")
        assertThat(CallSite("forge.persona", detail = "snikt").label()).isEqualTo("forge.persona[snikt]")
        assertThat(CallSite("forge.persona", 2, "snikt").label()).isEqualTo("forge.persona#2[snikt]")
    }

    @Nested
    inner class TracingClient {
        @Test
        fun `records each call priced by the model that answered`() {
            val events = mutableListOf<TraceEvent>()
            val answered = Scripted.endTurn("hello").copy(model = "fallback-model")
            val client = TracingLlmClient(
                ScriptedLlmClient(answered),
                { events += it },
                PriceTable(mapOf("fallback-model" to ModelPrice(1_000_000.0, 0.0))),
            )

            client.complete(request)

            val call = events.single() as TraceEvent.LlmCallCompleted
            assertThat(call.request).isEqualTo(request)
            assertThat(call.response).isEqualTo(answered)
            assertThat(call.costUsd).isEqualTo(100.0) // 100 input tokens at $1 per token
        }

        @Test
        fun `records failures and rethrows them`() {
            val events = mutableListOf<TraceEvent>()
            val client = TracingLlmClient({ throw LlmException("boom") }, { events += it }, PriceTable(emptyMap()))

            assertThatThrownBy { client.complete(request) }.isInstanceOf(LlmException::class.java)
            assertThat(events.single()).isInstanceOf(TraceEvent.LlmCallFailed::class.java)
        }
    }

    @Nested
    inner class Terminal {
        private val recorder = TerminalRecorder(ansiLevel = AnsiLevel.NONE, width = 500)
        private val meter = UsageMeter()
        private val tracer = TerminalTracer(Terminal(terminalInterface = recorder), meter)
        private val toolUse = ContentBlock.ToolUse("t1", "take_item", buildJsonObject { put("item_id", "key") })

        private fun call(usage: Usage = Usage(100, 20)) = TraceEvent.LlmCallCompleted(
            gm, request,
            Scripted.response(StopReason.ToolUse, ContentBlock.Thinking("Hmm \u001B[31mred", "sig"), toolUse, usage = usage),
            1200, 0.01,
        )

        @Test
        fun `shows the total input with the cache breakdown, not just the uncached remainder`() {
            tracer.record(call(Usage(inputTokens = 10, outputTokens = 5, cacheCreationInputTokens = 200, cacheReadInputTokens = 3_000)))

            val callLine = recorder.output().lines().single { "[gm#1]" in it }
            assertThat(callLine).contains("| in 3,210 (cache read 3,000, write 200) out 5 |")
        }

        @Test
        fun `summary shows caller, stop reason, tool calls, errors and totals`() {
            tracer.record(call())
            tracer.record(TraceEvent.ToolExecuted(gm, toolUse, ContentBlock.ToolResult("t1", "Item 'key' is not here.", isError = true)))

            val out = recorder.output()
            assertThat(out).contains("[gm#1]", "tool_use", "1.2s", "\$0.0100")
            assertThat(out).contains(">> take_item {\"item_id\":\"key\"}")
            assertThat(out).contains("<< take_item ERROR: Item 'key' is not here.")
            assertThat(out).contains("running totals")
            assertThat(out).doesNotContain("messages sent")
        }

        @Test
        fun `strips terminal escape sequences from model text`() {
            tracer.record(call())

            assertThat(recorder.output()).contains("Hmm [31mred").doesNotContain("\u001B")
        }

        @Test
        fun `keeps its own colours while stripping the model's escape codes`() {
            val colourRecorder = TerminalRecorder(ansiLevel = AnsiLevel.ANSI16, width = 500)
            TerminalTracer(Terminal(terminalInterface = colourRecorder), meter).record(call())

            val thinkingLine = colourRecorder.output().lines().single { "thinking" in it }
            assertThat(thinkingLine).startsWith("\u001B[").contains("Hmm [31mred")
            assertThat(thinkingLine.substringAfter("Hmm ")).doesNotContain("\u001B[31m")
        }

        @Test
        fun `full also prints the messages that were sent`() {
            tracer.level = TraceLevel.FULL
            tracer.record(call())

            assertThat(recorder.output()).contains("system prompt", "messages sent (1)", "\"role\": \"user\"")
        }

        @Test
        fun `off prints nothing`() {
            tracer.level = TraceLevel.OFF
            tracer.record(call())

            assertThat(recorder.output()).isEmpty()
        }
    }

    @Nested
    inner class WorkflowTerminal {
        private val recorder = TerminalRecorder(ansiLevel = AnsiLevel.NONE, width = 500)
        private val meter = UsageMeter()
        private val tracer = TerminalTracer(Terminal(terminalInterface = recorder), meter)
        private val map = CallSite("forge.map", 1)
        private val critic = CallSite("forge.critic", 1)
        private val scores = mapOf("coherence" to 8, "fun" to 6, "solvability" to 7)

        private fun lines() = recorder.output().lines().filter { it.isNotEmpty() }

        @Test
        fun `a workflow starts with a banner`() {
            tracer.record(TraceEvent.WorkflowStarted("forge", "haunted lighthouse"))

            assertThat(lines()).containsExactly("================ forge: haunted lighthouse ================")
        }

        @Test
        fun `a passed gate is one line`() {
            tracer.record(TraceEvent.GateChecked(map, emptyList()))

            assertThat(lines()).containsExactly("   + gate [forge.map#1] passed")
        }

        @Test
        fun `a failed gate lists each error`() {
            tracer.record(TraceEvent.GateChecked(map, listOf("room 'cellar' has no exit", "item 'key' is never placed", "too few rooms")))

            assertThat(lines()).containsExactly(
                "   x gate [forge.map#1] failed (3 errors)",
                "     - room 'cellar' has no exit",
                "     - item 'key' is never placed",
                "     - too few rooms",
            )
        }

        @Test
        fun `a single gate error is singular`() {
            tracer.record(TraceEvent.GateChecked(map, listOf("too few rooms")))

            assertThat(lines().first()).isEqualTo("   x gate [forge.map#1] failed (1 error)")
        }

        @Test
        fun `gate errors are truncated in summary and full in full`() {
            val long = "a".repeat(300)

            tracer.record(TraceEvent.GateChecked(map, listOf(long)))
            tracer.level = TraceLevel.FULL
            tracer.record(TraceEvent.GateChecked(map, listOf(long)))

            val errors = lines().filter { it.startsWith("     - ") }
            assertThat(errors).containsExactly("     - ${"a".repeat(240)}... (+60 chars)", "     - $long")
        }

        @Test
        fun `the critic shows each score, the overall and the verdict`() {
            tracer.record(TraceEvent.CriticScored(critic, scores, overall = 7.0, passScore = 7.0))
            tracer.record(TraceEvent.CriticScored(critic.copy(iteration = 2), scores, overall = 6.5, passScore = 7.0))

            assertThat(lines()).containsExactly(
                "   ~ critic [forge.critic#1] coherence 8, fun 6, solvability 7 -> 7.0 (pass >= 7.0): PASS",
                "   ~ critic [forge.critic#2] coherence 8, fun 6, solvability 7 -> 6.5 (pass >= 7.0): FAIL",
            )
        }

        @Test
        fun `a finished step shows its outcome and wall time`() {
            tracer.record(TraceEvent.StepFinished("forge", "map", "ok after 2 attempt(s)", 12_345))

            assertThat(lines()).containsExactly("   = step map: ok after 2 attempt(s) (12.3s)")
        }

        @Test
        fun `a workflow ends with a banner and the totals since it started`() {
            val traced = FanOutTracer(listOf(meter, tracer))
            val response = Scripted.endTurn("ok", usage = Usage(100, 20))

            traced.record(TraceEvent.LlmCallCompleted(gm, request, response, 10, 0.5)) // before the workflow: not counted
            traced.record(TraceEvent.WorkflowStarted("forge", "haunted lighthouse"))
            traced.record(TraceEvent.LlmCallCompleted(map, request, response, 10, 0.01))
            traced.record(TraceEvent.WorkflowEnded("forge", "ok", 45_200))

            assertThat(lines().last())
                .isEqualTo("================ forge ok | 45.2s | 1 calls, 100 in / 20 out, \$0.0100 ================")
        }

        @Test
        fun `strips escape sequences from the call site detail and workflow text`() {
            tracer.record(TraceEvent.WorkflowStarted("forge", "haunted\u001B[2J lighthouse"))
            tracer.record(TraceEvent.GateChecked(CallSite("forge.persona", 1, "sn\u001B[31mikt"), listOf("bad \u001B]0;title\u0007voice")))
            tracer.record(TraceEvent.StepFinished("forge", "persona", "ok\u001B[0m", 10))

            val out = recorder.output()
            assertThat(out).contains("[forge.persona#1[sn[31mikt]]", "haunted[2J lighthouse", "bad ]0;titlevoice")
            assertThat(out).doesNotContain("\u001B", "\u0007")
        }

        @Test
        fun `passes are green, critic failures yellow, gate failures red`() {
            val colourRecorder = TerminalRecorder(ansiLevel = AnsiLevel.ANSI16, width = 500)
            val colourTracer = TerminalTracer(Terminal(terminalInterface = colourRecorder), meter)

            colourTracer.record(TraceEvent.GateChecked(map, emptyList()))
            colourTracer.record(TraceEvent.GateChecked(map, listOf("too few rooms")))
            colourTracer.record(TraceEvent.CriticScored(critic, scores, overall = 7.0, passScore = 7.0))
            colourTracer.record(TraceEvent.CriticScored(critic, scores, overall = 6.5, passScore = 7.0))

            val out = colourRecorder.output().lines().filter { it.isNotEmpty() }
            assertThat(out).hasSize(5)
            assertThat(out[0]).startsWith("\u001B[32m").contains("passed")
            assertThat(out[1]).startsWith("\u001B[31m").contains("failed (1 error)")
            assertThat(out[2]).startsWith("\u001B[31m").contains("too few rooms")
            assertThat(out[3]).startsWith("\u001B[32m").contains("PASS")
            assertThat(out[4]).startsWith("\u001B[33m").contains("FAIL")
        }

        @Test
        fun `off prints no workflow events`() {
            tracer.level = TraceLevel.OFF
            tracer.record(TraceEvent.WorkflowStarted("forge", "haunted lighthouse"))
            tracer.record(TraceEvent.GateChecked(map, listOf("too few rooms")))
            tracer.record(TraceEvent.WorkflowEnded("forge", "ok", 1))

            assertThat(recorder.output()).isEmpty()
        }
    }

    @Test
    fun `the JSONL tracer writes one timestamped JSON object per event`(@TempDir dir: Path) {
        val tracer = JsonlTracer.newSession(dir.resolve("traces"))

        tracer.use {
            it.record(TraceEvent.TurnStarted(1, "look around"))
            it.record(TraceEvent.LoopAborted(gm, "iteration cap"))
        }

        val lines = Files.readAllLines(tracer.path).map { Json.parseToJsonElement(it).jsonObject }
        assertThat(lines).hasSize(2)
        assertThat(lines[0]["type"]!!.jsonPrimitive.content).isEqualTo("turn_started")
        assertThat(lines[0]).containsKey("ts")
        assertThat(lines[1]["reason"]!!.jsonPrimitive.content).isEqualTo("iteration cap")
    }

    @Test
    fun `the JSONL tracer writes the workflow events, and they read back`(@TempDir dir: Path) {
        val events = listOf(
            TraceEvent.WorkflowStarted("forge", "haunted lighthouse"),
            TraceEvent.GateChecked(CallSite("forge.persona", 2, "snikt"), listOf("missing field 'voice'")),
            TraceEvent.CriticScored(CallSite("forge.critic", 1), mapOf("coherence" to 8, "fun" to 6), overall = 7.0, passScore = 7.0),
            TraceEvent.StepFinished("forge", "map", "ok after 2 attempt(s)", 12_345),
            TraceEvent.WorkflowEnded("forge", "ok", 45_200),
        )
        val tracer = JsonlTracer(dir.resolve("forge.jsonl"))

        tracer.use { events.forEach(it::record) }

        fun json(text: String) = Json.parseToJsonElement(text).jsonObject
        val lines = Files.readAllLines(tracer.path).map { JsonObject(json(it) - "ts") }
        assertThat(lines).containsExactly(
            json("""{"type":"workflow_started","workflow":"forge","input":"haunted lighthouse","nested":false}"""),
            json(
                """{"type":"gate_checked","caller":{"component":"forge.persona","iteration":2,"detail":"snikt"},
                   "errors":["missing field 'voice'"]}""",
            ),
            json(
                """{"type":"critic_scored","caller":{"component":"forge.critic","iteration":1,"detail":null},
                   "scores":{"coherence":8,"fun":6},"overall":7.0,"passScore":7.0}""",
            ),
            json("""{"type":"step_finished","workflow":"forge","step":"map","outcome":"ok after 2 attempt(s)","wallMs":12345}"""),
            json("""{"type":"workflow_ended","workflow":"forge","outcome":"ok","wallMs":45200}"""),
        )
        assertThat(lines.map { Json.decodeFromJsonElement(TraceEvent.serializer(), it) }).isEqualTo(events)
    }
}
