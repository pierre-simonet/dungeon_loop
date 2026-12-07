package dungeonloop.agent

import dungeonloop.llm.ContentBlock
import dungeonloop.llm.Message
import dungeonloop.llm.Role

/**
 * The message history of one agent. Append-only: earlier messages are never edited, because
 * the API checks that replayed thinking blocks sit in an unchanged history.
 */
class Conversation {
    private val history = mutableListOf<Message>()

    val messages: List<Message> get() = history.toList()

    /**
     * Adds the player's input. If the history already ends with a user message (the previous turn
     * was aborted), the text joins that message instead of creating two user messages in a row.
     */
    fun appendUserText(text: String) {
        val last = history.lastOrNull()
        if (last?.role == Role.USER) {
            history[history.lastIndex] = last.copy(content = last.content + ContentBlock.Text(text))
        } else {
            history += Message.user(text)
        }
    }

    fun appendAssistant(content: List<ContentBlock>) {
        check(history.lastOrNull()?.role == Role.USER) { "An assistant message must follow a user message." }
        history += Message.assistant(content)
    }

    fun appendToolResults(results: List<ContentBlock.ToolResult>) {
        check(history.lastOrNull()?.role == Role.ASSISTANT) { "Tool results must follow the assistant's tool calls." }
        history += Message.user(results)
    }
}
