package dungeonloop.llm

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Test fake: replays canned responses in order and records every request it receives,
 * so tests can assert on exactly what would have been sent to the API.
 */
class ScriptedLlmClient(vararg responses: LlmResponse) : LlmClient {
    private val script = ArrayDeque(responses.toList())
    val requests = mutableListOf<LlmRequest>()

    override fun complete(request: LlmRequest): LlmResponse {
        requests += request
        return script.removeFirstOrNull()
            ?: throw AssertionError("ScriptedLlmClient ran out of responses at call #${requests.size}")
    }

    val remaining: Int get() = script.size
}

/** Builders for canned responses. Safe to call from several threads (see [RoutingLlmClient]). */
object Scripted {
    private val counter = AtomicInteger()

    fun response(stopReason: StopReason, vararg blocks: ContentBlock, usage: Usage = Usage(100, 20)) =
        LlmResponse(id = "msg_${counter.incrementAndGet()}", model = "scripted-model", content = blocks.toList(), stopReason = stopReason, usage = usage)

    fun endTurn(text: String, usage: Usage = Usage(100, 20)) =
        response(StopReason.EndTurn, ContentBlock.Text(text), usage = usage)

    /** A structured-output answer: end_turn with the JSON as its only text block. */
    fun json(text: String, usage: Usage = Usage(100, 20)) = endTurn(text, usage)

    fun toolCalls(vararg uses: ContentBlock.ToolUse, usage: Usage = Usage(100, 20)) =
        response(StopReason.ToolUse, *uses, usage = usage)

    fun use(id: String, name: String, input: JsonObject = buildJsonObject {}) = ContentBlock.ToolUse(id, name, input)
}
