package dungeonloop.agent

import dungeonloop.llm.ContentBlock
import dungeonloop.llm.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** What a tool returns: JSON for the model, or an error message (sent with is_error = true). */
sealed interface ToolOutput {
    data class Ok(val json: String) : ToolOutput
    data class Error(val message: String) : ToolOutput
}

/** A tool = a name, a description and an explicit JSON Schema (all sent to the model) + our handler. */
class ToolDef(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val handler: (ToolArgs) -> ToolOutput,
) {
    val spec: ToolSpec get() = ToolSpec(name, description, inputSchema)
}

/** Thrown by [ToolArgs] accessors; the registry turns it into an error result the model can act on. */
class InvalidToolInput(message: String) : RuntimeException(message)

/** Typed access to a tool_use input. The input comes from the model: treat it as untrusted. */
class ToolArgs(val input: JsonObject) {

    fun string(name: String): String =
        optionalString(name) ?: throw InvalidToolInput("Missing required argument '$name'.")

    fun optionalString(name: String): String? {
        val value = input[name] ?: return null
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw InvalidToolInput("Argument '$name' must be a string, got: $value")
        if (text.isBlank()) throw InvalidToolInput("Argument '$name' must not be blank.")
        if (text.length > MAX_STRING) throw InvalidToolInput("Argument '$name' is too long (max $MAX_STRING characters).")
        return text
    }

    fun int(name: String): Int {
        val value = input[name] ?: throw InvalidToolInput("Missing required argument '$name'.")
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: throw InvalidToolInput("Argument '$name' must be an integer, got: $value")
    }

    companion object {
        const val MAX_STRING = 500
    }
}

class ToolRegistry(tools: List<ToolDef>) {
    private val byName: Map<String, ToolDef> = tools.associateBy { it.name }

    init {
        require(byName.size == tools.size) { "Duplicate tool names: ${tools.map { it.name }}" }
    }

    val specs: List<ToolSpec> get() = byName.values.map { it.spec }

    /** Runs one tool call. Never throws: every problem becomes a tool_result with is_error = true. */
    fun execute(use: ContentBlock.ToolUse): ContentBlock.ToolResult {
        val tool = byName[use.name]
            ?: return error(use, "Unknown tool '${use.name}'. Available tools: ${byName.keys.joinToString()}.")
        val output = try {
            tool.handler(ToolArgs(use.input))
        } catch (e: InvalidToolInput) {
            ToolOutput.Error(e.message ?: "Invalid input.")
        } catch (e: RuntimeException) {
            ToolOutput.Error("Internal error in tool '${use.name}': ${e.javaClass.simpleName}.")
        }
        return when (output) {
            is ToolOutput.Ok -> ContentBlock.ToolResult(use.id, output.json)
            is ToolOutput.Error -> error(use, output.message)
        }
    }

    private fun error(use: ContentBlock.ToolUse, message: String) = ContentBlock.ToolResult(use.id, message, isError = true)
}
