package dungeonloop.llm

import com.anthropic.client.AnthropicClient
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.RedactedThinkingBlockParam
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ThinkingBlockParam
import com.anthropic.models.messages.ThinkingConfigAdaptive
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.ToolUseBlockParam
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import com.anthropic.models.messages.Message as SdkMessage

/**
 * Adapter from our LlmClient port to the official Anthropic Java SDK (Messages API, GA endpoint).
 * It only maps types and errors: it never loops and never executes tools.
 *
 * @param client null when no API key was found: calls then fail with a clear message.
 */
class AnthropicLlmClient(
    private val client: AnthropicClient?,
    private val promptCaching: Boolean = false,
) : LlmClient, AutoCloseable {

    val isConfigured: Boolean get() = client != null

    /** Releases the SDK's HTTP resources so the JVM can exit. */
    override fun close() {
        client?.close()
    }

    override fun complete(request: LlmRequest): LlmResponse {
        val sdk = client ?: throw LlmException("No API key (ANTHROPIC_API_KEY or .env): cannot call the model.")
        return try {
            AnthropicMapping.fromSdk(sdk.messages().create(AnthropicMapping.toParams(request, promptCaching)))
        } catch (e: UnauthorizedException) {
            throw LlmException("Authentication failed: check ANTHROPIC_API_KEY (the environment variable wins over .env).", e)
        } catch (e: RateLimitException) {
            throw LlmException("Rate limited by the API (after SDK retries).", e)
        } catch (e: OverloadedException) {
            throw LlmException("The API is overloaded (after SDK retries).", e)
        } catch (e: AnthropicServiceException) {
            throw LlmException("API error ${e.statusCode()}: ${e.message}", e)
        } catch (e: AnthropicIoException) {
            throw LlmException("Network error talking to the API: ${e.message}", e)
        } catch (e: AnthropicException) {
            // Anything else from the SDK (e.g. a response missing a required field): keep it in the trace.
            throw LlmException("Anthropic SDK error: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
}

/** Pure mapping functions, kept separate so they can be unit-tested without the network. */
internal object AnthropicMapping {

    fun toParams(request: LlmRequest, promptCaching: Boolean = false): MessageCreateParams {
        val builder = MessageCreateParams.builder()
            .model(request.model)
            .maxTokens(request.maxTokens.toLong())
            .system(request.system)
            .messages(request.messages.map(::toParam))
        request.tools.forEach { builder.addTool(toTool(it)) }
        request.thinkingDisplay?.let { display ->
            val sdkDisplay = when (display) {
                ThinkingDisplay.SUMMARIZED -> ThinkingConfigAdaptive.Display.SUMMARIZED
                ThinkingDisplay.OMITTED -> ThinkingConfigAdaptive.Display.OMITTED
            }
            builder.thinking(ThinkingConfigAdaptive.builder().display(sdkDisplay).build())
        }
        toOutputConfig(request)?.let { builder.outputConfig(it) }
        if (promptCaching) builder.cacheControl(CacheControlEphemeral.builder().build())
        return builder.build()
    }

    /** One output_config for both settings; null (nothing sent) when neither is set. */
    private fun toOutputConfig(request: LlmRequest): OutputConfig? {
        if (request.effort == null && request.outputSchema == null) return null
        val config = OutputConfig.builder()
        // Only set what we have: the builder would send an explicit `null` for a null argument.
        request.effort?.let { config.effort(toEffort(it)) }
        request.outputSchema?.let { schema ->
            config.format(
                JsonOutputFormat.builder() // type defaults to "json_schema"
                    .schema(JsonOutputFormat.Schema.builder().additionalProperties(schema.mapValues { toJsonValue(it.value) }).build())
                    .build(),
            )
        }
        return config.build()
    }

    /** @throws AnthropicException (e.g. AnthropicInvalidDataException) when a required field is missing. */
    fun fromSdk(message: SdkMessage): LlmResponse {
        val usage = message.usage()
        return LlmResponse(
            id = message.id(),
            model = message.model().asString(),
            content = message.content().map(::fromSdkBlock),
            stopReason = toStopReason(message),
            usage = Usage(
                inputTokens = usage.inputTokens(),
                outputTokens = usage.outputTokens(),
                cacheCreationInputTokens = usage.cacheCreationInputTokens().orElse(0L),
                cacheReadInputTokens = usage.cacheReadInputTokens().orElse(0L),
            ),
        )
    }

    private fun toParam(message: Message): MessageParam {
        val blocks = message.content.map(::toBlockParam)
        return when (message.role) {
            Role.USER -> MessageParam.ofUserOfContentBlockParams(blocks)
            Role.ASSISTANT -> MessageParam.ofAssistantOfContentBlockParams(blocks)
        }
    }

    private fun toBlockParam(block: ContentBlock): ContentBlockParam = when (block) {
        is ContentBlock.Text -> ContentBlockParam.ofText(TextBlockParam.builder().text(block.text).build())
        is ContentBlock.ToolUse -> ContentBlockParam.ofToolUse(
            ToolUseBlockParam.builder()
                .id(block.id)
                .name(block.name)
                .input(ToolUseBlockParam.Input.builder().additionalProperties(block.input.mapValues { toJsonValue(it.value) }).build())
                .build(),
        )
        is ContentBlock.ToolResult -> ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder().toolUseId(block.toolUseId).content(block.content).isError(block.isError).build(),
        )
        is ContentBlock.Thinking -> ContentBlockParam.ofThinking(
            ThinkingBlockParam.builder().thinking(block.thinking).signature(block.signature).build(),
        )
        is ContentBlock.RedactedThinking -> ContentBlockParam.ofRedactedThinking(
            RedactedThinkingBlockParam.builder().data(block.data).build(),
        )
    }

    private fun toTool(spec: ToolSpec): Tool {
        val schema = spec.inputSchema
        val inputSchema = Tool.InputSchema.builder()
        (schema["properties"] as? JsonObject)?.let { properties ->
            inputSchema.properties(
                Tool.InputSchema.Properties.builder()
                    .additionalProperties(properties.mapValues { toJsonValue(it.value) })
                    .build(),
            )
        }
        (schema["required"] as? JsonArray)?.let { required ->
            inputSchema.required(required.map { (it as JsonPrimitive).content })
        }
        schema.filterKeys { it !in setOf("type", "properties", "required") }
            .forEach { (key, value) -> inputSchema.putAdditionalProperty(key, toJsonValue(value)) }
        return Tool.builder().name(spec.name).description(spec.description).inputSchema(inputSchema.build()).build()
    }

    private fun fromSdkBlock(block: com.anthropic.models.messages.ContentBlock): ContentBlock = when {
        block.text().isPresent -> ContentBlock.Text(block.text().get().text())
        block.toolUse().isPresent -> block.toolUse().get().let {
            ContentBlock.ToolUse(it.id(), it.name(), fromJsonValue(it._input()).jsonObject)
        }
        block.thinking().isPresent -> block.thinking().get().let { ContentBlock.Thinking(it.thinking(), it.signature()) }
        block.redactedThinking().isPresent -> ContentBlock.RedactedThinking(block.redactedThinking().get().data())
        // Never drop a block silently: the history must be replayed verbatim.
        else -> throw LlmException("Unsupported content block from the API: ${block._json().orElse(null)}")
    }

    private fun toStopReason(message: SdkMessage): StopReason {
        val raw = message.stopReason().map { it.asString() }.orElse("none")
        return when (raw) {
            "end_turn" -> StopReason.EndTurn
            "tool_use" -> StopReason.ToolUse
            "max_tokens" -> StopReason.MaxTokens
            "refusal" -> {
                val details = message.stopDetails().orElse(null)
                StopReason.Refusal(
                    category = details?.category()?.map { it.asString() }?.orElse(null),
                    explanation = details?.explanation()?.orElse(null),
                )
            }
            else -> StopReason.Other(raw)
        }
    }

    private fun toEffort(effort: Effort): OutputConfig.Effort = when (effort) {
        Effort.LOW -> OutputConfig.Effort.LOW
        Effort.MEDIUM -> OutputConfig.Effort.MEDIUM
        Effort.HIGH -> OutputConfig.Effort.HIGH
        Effort.XHIGH -> OutputConfig.Effort.XHIGH
        Effort.MAX -> OutputConfig.Effort.MAX
    }

    // kotlinx JSON <-> SDK JsonValue, through JSON text: exact, and keeps Jackson out of the rest of the code.
    fun toJsonValue(element: JsonElement): JsonValue =
        JsonValue.fromJsonNode(jsonMapper().readTree(Json.encodeToString(JsonElement.serializer(), element)))

    fun fromJsonValue(value: JsonValue): JsonElement =
        Json.parseToJsonElement(jsonMapper().writeValueAsString(value))
}
