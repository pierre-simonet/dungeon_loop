package dungeonloop.trace

import com.github.ajalt.mordant.rendering.TextColors.blue
import com.github.ajalt.mordant.rendering.TextColors.cyan
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.green
import com.github.ajalt.mordant.rendering.TextColors.magenta
import com.github.ajalt.mordant.rendering.TextColors.red
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.rendering.TextStyles.dim
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.Message
import dungeonloop.llm.StopReason
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale

enum class TraceLevel { OFF, SUMMARY, FULL }

/**
 * Renders the trace in the terminal. The level can be changed at runtime with /trace.
 * Text that comes from the model or the user goes through [clean] BEFORE being styled
 * (cleaning after styling would also strip our own colour codes).
 * [record] is synchronized, so events from parallel workflow steps never interleave mid-event.
 * Put the [UsageMeter] before this tracer in a [FanOutTracer]: the totals it prints are read from it.
 */
class TerminalTracer(
    private val terminal: Terminal,
    private val meter: UsageMeter,
    @Volatile var level: TraceLevel = TraceLevel.SUMMARY,
) : Tracer {
    private val prettyJson = Json { prettyPrint = true }
    private val systemPromptShown = mutableSetOf<String>()

    @Synchronized
    override fun record(event: TraceEvent) {
        if (level == TraceLevel.OFF) return
        when (event) {
            is TraceEvent.SessionStarted -> line(gray("trace: session started - ${event.world.clean()} - models ${event.models}"))
            is TraceEvent.TurnStarted -> line(gray("---------------- turn ${event.turn} ----------------"))
            is TraceEvent.LlmCallCompleted -> llmCall(event)
            is TraceEvent.LlmCallFailed ->
                line(red("[${event.caller.tag()}] ${event.model} call FAILED after ${seconds(event.latencyMs)}: ${event.error.clean()}"))
            is TraceEvent.ToolExecuted -> toolResult(event)
            is TraceEvent.StateChanged -> line(blue("   * state: ${event.kind} ${event.detail.clean()}"))
            is TraceEvent.LoopAborted -> line((red + bold)("   !! [${event.caller.tag()}] loop aborted: ${event.reason.clean()}"))
            is TraceEvent.TurnEnded ->
                line(gray("---------------- turn ${event.turn} ${event.outcome.clean()} | ${meter.turn.short()} ----------------"))
            is TraceEvent.WorkflowStarted ->
                line(gray("================ ${event.workflow.clean()}: ${event.input.oneLine()} ================"))
            is TraceEvent.GateChecked -> gate(event)
            is TraceEvent.CriticScored -> critic(event)
            is TraceEvent.StepFinished ->
                line(gray("   = step ${event.step.clean()}: ${event.outcome.oneLine()} (${seconds(event.wallMs)})"))
            // The meter restarted its `turn` totals on WorkflowStarted: these are the workflow's.
            is TraceEvent.WorkflowEnded -> line(
                gray("================ ${event.workflow.clean()} ${event.outcome.oneLine()} | ${seconds(event.wallMs)} | ${meter.turn.short()} ================"),
            )
            is TraceEvent.Routed -> line(magenta("   > route [${event.caller.tag()}] ${event.route.clean()}: ${event.reason.oneLine()}"))
            is TraceEvent.LawyerChecked -> lawyer(event)
            is TraceEvent.ActionRejected ->
                line(red("   << REJECTED [${event.caller.tag()}] ${event.action.oneLine()}: ${event.reason.oneLine()}"))
        }
    }

    private fun lawyer(event: TraceEvent.LawyerChecked) {
        if (event.issues.isEmpty()) {
            line(green("   + lawyer [${event.caller.tag()}] the narration matches the state changes"))
            return
        }
        val then = if (event.correcting) "sending the critique back once" else "audit only"
        line(red("   x lawyer [${event.caller.tag()}] ${event.issues.size} mismatch(es), $then:"))
        val max = if (level == TraceLevel.FULL) Int.MAX_VALUE else 240
        event.issues.forEach { line(red("     - ${it.oneLine().truncate(max)}")) }
    }

    private fun gate(event: TraceEvent.GateChecked) {
        val errors = event.errors
        if (errors.isEmpty()) {
            line(green("   + gate [${event.caller.tag()}] passed"))
            return
        }
        line(red("   x gate [${event.caller.tag()}] failed (${errors.size} ${if (errors.size == 1) "error" else "errors"})"))
        val max = if (level == TraceLevel.FULL) Int.MAX_VALUE else 240
        errors.forEach { line(red("     - ${it.oneLine().truncate(max)}")) }
    }

    private fun critic(event: TraceEvent.CriticScored) {
        val scores = event.scores.entries.joinToString { (criterion, score) -> "${criterion.clean()} $score" }
        val passed = event.overall >= event.passScore
        val text = "   ~ critic [${event.caller.tag()}] $scores -> ${oneDecimal(event.overall)}" +
            " (pass >= ${oneDecimal(event.passScore)}): ${if (passed) "PASS" else "FAIL"}"
        line(if (passed) green(text) else yellow(text))
    }

    private fun llmCall(event: TraceEvent.LlmCallCompleted) {
        val request = event.request
        val response = event.response
        if (level == TraceLevel.FULL) {
            if (systemPromptShown.add(event.caller.component)) {
                line(dim("   system prompt (${event.caller.component}, sent with every call):"))
                line(dim(request.system.clean().indent()))
                line(dim("   tools: ${request.tools.joinToString { it.name }.ifEmpty { "none" }}"))
            }
            line(dim("   messages sent (${request.messages.size}):"))
            line(dim(prettyJson.encodeToString(ListSerializer(Message.serializer()), request.messages).clean().indent()))
        }
        val usage = response.usage
        val stop = when (val reason = response.stopReason) {
            StopReason.EndTurn -> green("end_turn")
            StopReason.ToolUse -> yellow("tool_use")
            StopReason.MaxTokens -> red("max_tokens")
            is StopReason.Refusal -> red("refusal(${reason.category?.clean() ?: "?"})")
            is StopReason.Other -> red(reason.raw.clean())
        }
        line(
            cyan("[${event.caller.tag()}] ") + "${response.model.clean()} -> " + stop +
                gray(
                    " | in ${fmt(usage.totalInputTokens)} (cache read ${fmt(usage.cacheReadInputTokens)}, write ${fmt(usage.cacheCreationInputTokens)})" +
                        " out ${fmt(usage.outputTokens)} | ${seconds(event.latencyMs)} | ${money(event.costUsd)}",
                ),
        )
        val max = if (level == TraceLevel.FULL) Int.MAX_VALUE else 240
        response.content.forEach { block ->
            when (block) {
                is ContentBlock.Thinking ->
                    line(magenta("   ~ thinking: ${block.thinking.ifBlank { "(omitted)" }.oneLine().truncate(max)}"))
                is ContentBlock.RedactedThinking -> line(magenta("   ~ thinking: (redacted)"))
                is ContentBlock.Text -> line(gray("   \" ${block.text.oneLine().truncate(max)}"))
                is ContentBlock.ToolUse -> line(yellow("   >> ${block.name.clean()} ${block.input.toString().clean()}"))
                is ContentBlock.ToolResult -> Unit // never in a response
            }
        }
        line(gray("   running totals - turn: ${meter.turn.short()} | session: ${meter.session.short()}"))
    }

    private fun toolResult(event: TraceEvent.ToolExecuted) {
        val max = if (level == TraceLevel.FULL) Int.MAX_VALUE else 160
        val name = event.toolUse.name.clean()
        val content = event.result.content.oneLine().truncate(max)
        if (event.result.isError) {
            line(red("   << $name ERROR: $content"))
        } else {
            line(green("   << $name: $content"))
        }
    }

    /** Prints an already-styled line. */
    private fun line(text: String) = terminal.println(text)

    private fun String.clean() = safeForTerminal()
    private fun String.oneLine() = clean().replace(Regex("\\s*\\n\\s*"), " / ")
    private fun String.indent() = lines().joinToString("\n") { "     $it" }

    /** The label, cleaned: a detail can come from the model (e.g. an NPC's name). */
    private fun CallSite.tag() = label().clean()

    private fun oneDecimal(value: Double) = String.format(Locale.ROOT, "%.1f", value)
}

/** component, then #iteration and [detail] when set: `gm`, `forge.map#2`, `forge.persona#2[snikt]`. */
fun CallSite.label(): String =
    component + iteration?.let { "#$it" }.orEmpty() + detail?.let { "[$it]" }.orEmpty()

fun fmt(tokens: Long): String = String.format(Locale.ROOT, "%,d", tokens)

fun money(usd: Double?): String = if (usd == null) "\$?" else String.format(Locale.ROOT, "\$%.4f", usd)

fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1fs", ms / 1000.0)

fun Totals.short(): String =
    "$llmCalls calls, ${fmt(usage.totalInputTokens)} in / ${fmt(usage.outputTokens)} out, ${money(costUsd)}" +
        if (unpricedCalls > 0) " (+$unpricedCalls unpriced)" else ""
