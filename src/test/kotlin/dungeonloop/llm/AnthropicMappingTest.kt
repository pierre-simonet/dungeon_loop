package dungeonloop.llm

import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import com.anthropic.models.messages.Message as SdkMessage

class AnthropicMappingTest {

    private val schema = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("item_id") { put("type", "string"); put("description", "The item") }
        }
        putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("item_id")) }
    }

    private val request = LlmRequest(
        caller = CallSite("gm", 2),
        model = "claude-sonnet-5-5",
        system = "You are the GM.",
        maxTokens = 4096,
        effort = Effort.MEDIUM,
        thinkingDisplay = ThinkingDisplay.SUMMARIZED,
        tools = listOf(ToolSpec("take_item", "Take an item.", schema)),
        messages = listOf(
            Message.user("I take the key"),
            Message.assistant(
                listOf(
                    ContentBlock.Thinking("The player wants the key.", "sig-abc=="),
                    ContentBlock.Text("Let me check."),
                    ContentBlock.ToolUse("toolu_1", "take_item", buildJsonObject { put("item_id", "key") }),
                ),
            ),
            Message.user(listOf(ContentBlock.ToolResult("toolu_1", "Item 'key' is not here.", isError = true))),
        ),
    )

    private fun sentJson(request: LlmRequest, caching: Boolean = false): JsonObject =
        Json.parseToJsonElement(jsonMapper().writeValueAsString(AnthropicMapping.toParams(request, caching)._body())).jsonObject

    @Test
    fun `maps the request to the exact Messages API body`() {
        val body = sentJson(request)

        assertThat(body["model"]!!.jsonPrimitive.content).isEqualTo("claude-sonnet-5-5")
        assertThat(body["max_tokens"]!!.jsonPrimitive.content).isEqualTo("4096")
        assertThat(body["system"]!!.jsonPrimitive.content).isEqualTo("You are the GM.")
        assertThat(body["thinking"]).isEqualTo(Json.parseToJsonElement("""{"type":"adaptive","display":"summarized"}"""))
        assertThat(body["output_config"]).isEqualTo(Json.parseToJsonElement("""{"effort":"medium"}"""))
        assertThat(body).doesNotContainKey("cache_control")
        assertThat(body["tools"]).isEqualTo(
            Json.parseToJsonElement(
                """[{"name":"take_item","description":"Take an item.","input_schema":
                   {"type":"object","properties":{"item_id":{"type":"string","description":"The item"}},"required":["item_id"]}}]""",
            ),
        )
    }

    @Test
    fun `replays every block verbatim, thinking signature included`() {
        val messages = sentJson(request)["messages"]!!.jsonArray

        assertThat(messages[1]).isEqualTo(
            Json.parseToJsonElement(
                """{"role":"assistant","content":[
                     {"type":"thinking","thinking":"The player wants the key.","signature":"sig-abc=="},
                     {"type":"text","text":"Let me check."},
                     {"type":"tool_use","id":"toolu_1","name":"take_item","input":{"item_id":"key"}}]}""",
            ),
        )
        assertThat(messages[2]).isEqualTo(
            Json.parseToJsonElement(
                """{"role":"user","content":[
                     {"type":"tool_result","tool_use_id":"toolu_1","content":"Item 'key' is not here.","is_error":true}]}""",
            ),
        )
    }

    @Test
    fun `our own serialization has the same shape as the API body`() {
        val ours = Json.encodeToJsonElement(Message.serializer(), request.messages[1])

        assertThat(ours).isEqualTo(sentJson(request)["messages"]!!.jsonArray[1])
    }

    @Nested
    inner class StructuredOutputs {
        private val adventure = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string") }
                putJsonObject("rooms") { put("type", "array"); putJsonObject("items") { put("type", "string") } }
            }
            putJsonArray("required") { add(JsonPrimitive("title")); add(JsonPrimitive("rooms")) }
            put("additionalProperties", false)
        }
        private val adventureJson = """{"type":"object",
            "properties":{"title":{"type":"string"},"rooms":{"type":"array","items":{"type":"string"}}},
            "required":["title","rooms"],"additionalProperties":false}"""
        private val forge = LlmRequest(CallSite("forge.map", 1), "claude-sonnet-5-5", "Design a map.", listOf(Message.user("lighthouse")), maxTokens = 2048)

        @Test
        fun `effort and schema share one output_config`() {
            val body = sentJson(forge.copy(effort = Effort.LOW, outputSchema = adventure))

            assertThat(body["output_config"]).isEqualTo(
                Json.parseToJsonElement("""{"effort":"low","format":{"type":"json_schema","schema":$adventureJson}}"""),
            )
        }

        @Test
        fun `a schema alone sends only the format`() {
            val body = sentJson(forge.copy(outputSchema = adventure))

            assertThat(body["output_config"]).isEqualTo(
                Json.parseToJsonElement("""{"format":{"type":"json_schema","schema":$adventureJson}}"""),
            )
        }

        @Test
        fun `neither effort nor schema sends no output_config at all`() {
            assertThat(sentJson(forge)).doesNotContainKey("output_config")
        }
    }

    @Test
    fun `prompt caching adds top-level cache_control`() {
        assertThat(sentJson(request, caching = true)["cache_control"])
            .isEqualTo(Json.parseToJsonElement("""{"type":"ephemeral"}"""))
    }

    @Test
    fun `maps a response with thinking, text and tool use`() {
        val response = AnthropicMapping.fromSdk(
            sdkMessage(
                """{"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5-5","stop_reason":"tool_use",
                    "content":[
                      {"type":"thinking","thinking":"Check the room first.","signature":"sig=="},
                      {"type":"text","text":"Looking around..."},
                      {"type":"tool_use","id":"toolu_9","name":"look_around","input":{}}],
                    "usage":{"input_tokens":1200,"output_tokens":80,"cache_creation_input_tokens":0,"cache_read_input_tokens":300}}""",
            ),
        )

        assertThat(response.model).isEqualTo("claude-sonnet-5-5")
        assertThat(response.stopReason).isEqualTo(StopReason.ToolUse)
        assertThat(response.content).containsExactly(
            ContentBlock.Thinking("Check the room first.", "sig=="),
            ContentBlock.Text("Looking around..."),
            ContentBlock.ToolUse("toolu_9", "look_around", buildJsonObject {}),
        )
        assertThat(response.usage).isEqualTo(Usage(1200, 80, 0, 300))
    }

    @Test
    fun `maps a refusal with its category`() {
        val response = AnthropicMapping.fromSdk(
            sdkMessage(
                """{"id":"msg_2","type":"message","role":"assistant","model":"claude-sonnet-5-5","stop_reason":"refusal",
                    "stop_details":{"type":"refusal","category":"cyber","explanation":"nope"},
                    "content":[],"usage":{"input_tokens":10,"output_tokens":0}}""",
            ),
        )

        assertThat(response.stopReason).isEqualTo(StopReason.Refusal("cyber", "nope"))
    }

    @Test
    fun `keeps unknown stop reasons raw`() {
        val response = AnthropicMapping.fromSdk(
            sdkMessage(
                """{"id":"msg_3","type":"message","role":"assistant","model":"m","stop_reason":"pause_turn",
                    "content":[],"usage":{"input_tokens":1,"output_tokens":1}}""",
            ),
        )

        assertThat(response.stopReason).isEqualTo(StopReason.Other("pause_turn"))
    }

    @Test
    fun `fails loudly on a content block it cannot replay`() {
        val message = sdkMessage(
            """{"id":"msg_4","type":"message","role":"assistant","model":"m","stop_reason":"end_turn",
                "content":[{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{}}],
                "usage":{"input_tokens":1,"output_tokens":1}}""",
        )

        assertThatThrownBy { AnthropicMapping.fromSdk(message) }
            .isInstanceOf(LlmException::class.java)
            .hasMessageContaining("Unsupported content block")
    }

    /** complete() maps the SDK call AND this mapping inside one try, so such failures surface as LlmException. */
    @Test
    fun `a response missing a required field fails with an SDK exception, not silently`() {
        val noSignature = sdkMessage(
            """{"id":"msg_5","type":"message","role":"assistant","model":"m","stop_reason":"end_turn",
                "content":[{"type":"thinking","thinking":"hm"}],"usage":{"input_tokens":1,"output_tokens":1}}""",
        )

        assertThatThrownBy { AnthropicMapping.fromSdk(noSignature) }.isInstanceOf(AnthropicException::class.java)
    }

    @Test
    fun `a missing API key fails with a clear message`() {
        assertThatThrownBy { AnthropicLlmClient(client = null).complete(request) }
            .isInstanceOf(LlmException::class.java)
            .hasMessageContaining("ANTHROPIC_API_KEY")
    }

    private fun sdkMessage(json: String): SdkMessage = jsonMapper().readValue(json, SdkMessage::class.java)
}
