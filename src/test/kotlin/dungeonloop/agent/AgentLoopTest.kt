package dungeonloop.agent

import dungeonloop.agent.gm.GameMasterTools
import dungeonloop.agent.gm.GameSession
import dungeonloop.domain.Dice
import dungeonloop.domain.ItemId
import dungeonloop.domain.TestWorld
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.ContentBlock.ToolResult
import dungeonloop.llm.LlmException
import dungeonloop.llm.Message
import dungeonloop.llm.Role
import dungeonloop.llm.Scripted
import dungeonloop.llm.Scripted.use
import dungeonloop.llm.ScriptedLlmClient
import dungeonloop.llm.StopReason
import dungeonloop.llm.Usage
import dungeonloop.trace.TraceEvent
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AgentLoopTest {

    private val events = mutableListOf<TraceEvent>()
    private val executed = mutableListOf<String>()

    /** Fake tools that just record that they ran. */
    private val echoTools = ToolRegistry(
        listOf("look", "listen", "smell").map { name ->
            ToolDef(name, "Fake $name tool.", emptyObjectSchema()) { args ->
                executed += name
                ToolOutput.Ok("""{"tool":"$name","args":${args.raw}}""")
            }
        },
    )

    private fun agent(tools: ToolRegistry = echoTools, maxIterations: Int = 8) =
        AgentSpec(name = "gm", model = "test-model", systemPrompt = "You are a test GM.", tools = tools, maxIterations = maxIterations)

    private fun run(
        llm: ScriptedLlmClient,
        input: String,
        conversation: Conversation = Conversation(),
        agent: AgentSpec = agent(),
        budget: TokenBudget = TokenBudget.UNLIMITED,
    ) = runAgentTurn(agent, conversation, input, llm, { events += it }, budget)

    @Test
    fun `end_turn on the first call returns the narration`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("The torch flickers."))
        val conversation = Conversation()

        val outcome = run(llm, "I wait", conversation)

        assertThat(outcome).isEqualTo(TurnOutcome.Completed("The torch flickers.", iterations = 1))
        assertThat(llm.requests.single().messages).containsExactly(Message.user("I wait"))
        assertThat(llm.requests.single().tools.map { it.name }).containsExactly("look", "listen", "smell")
        assertThat(conversation.messages.map { it.role }).containsExactly(Role.USER, Role.ASSISTANT)
    }

    @Test
    fun `a single tool call is executed and its result sent back with the matching id`() {
        val toolCall = Scripted.response(StopReason.ToolUse, ContentBlock.Text("Let me look."), use("toolu_1", "look"))
        val llm = ScriptedLlmClient(toolCall, Scripted.endTurn("You see a door."))

        val outcome = run(llm, "look around")

        assertThat(outcome).isEqualTo(TurnOutcome.Completed("You see a door.", iterations = 2))
        assertThat(llm.requests[1].messages).containsExactly(
            Message.user("look around"),
            Message.assistant(toolCall.content), // verbatim, text block included
            Message.user(listOf(ToolResult("toolu_1", """{"tool":"look","args":{}}"""))),
        )
        assertThat(llm.requests.map { it.caller.iteration }).containsExactly(1, 2)
    }

    @Test
    fun `several tool calls in one response are all executed in order and answered in one message`() {
        val llm = ScriptedLlmClient(
            Scripted.toolCalls(use("a", "smell"), use("b", "look"), use("c", "listen")),
            Scripted.endTurn("Done."),
        )

        run(llm, "I take in my surroundings")

        assertThat(executed).containsExactly("smell", "look", "listen")
        val results = llm.requests[1].messages.last()
        assertThat(results.role).isEqualTo(Role.USER)
        assertThat(results.content.map { (it as ToolResult).toolUseId }).containsExactly("a", "b", "c")
        assertThat(events.filterIsInstance<TraceEvent.ToolExecuted>().map { it.toolUse.name }).containsExactly("smell", "look", "listen")
    }

    @Test
    fun `an invalid tool call returns an error result and the model can correct itself`() {
        val session = GameSession(TestWorld.start(), Dice.seeded(1)) { events += it }
        val tools = GameMasterTools(session).registry()
        val llm = ScriptedLlmClient(
            Scripted.toolCalls(use("t1", "take_item", buildJsonObject { put("item_id", "key") })), // the key is in the cellar
            Scripted.toolCalls(use("t2", "take_item", buildJsonObject { put("item_id", "potion") })),
            Scripted.endTurn("You pocket the potion."),
        )

        val outcome = run(llm, "I grab whatever is useful", agent = agent(tools))

        val firstResult = llm.requests[1].messages.last().content.single() as ToolResult
        assertThat(firstResult.isError).isTrue()
        assertThat(firstResult.content).contains("not in 'hall'", "potion", "rock")
        assertThat(outcome).isInstanceOf(TurnOutcome.Completed::class.java)
        assertThat(session.state.player.inventory).containsExactly(ItemId("potion"))
    }

    @Test
    fun `an unknown tool name returns an error listing the available tools`() {
        val llm = ScriptedLlmClient(Scripted.toolCalls(use("t1", "teleport")), Scripted.endTurn("Nothing happens."))

        run(llm, "I teleport")

        val result = llm.requests[1].messages.last().content.single() as ToolResult
        assertThat(result.isError).isTrue()
        assertThat(result.content).contains("Unknown tool 'teleport'", "look", "listen", "smell")
    }

    @Test
    fun `the iteration cap aborts the turn without running the last tool calls, and the next turn is well-formed`() {
        val conversation = Conversation()
        val llm = ScriptedLlmClient(
            Scripted.toolCalls(use("t1", "look")),
            Scripted.toolCalls(use("t2", "listen")), // 2nd call = cap: never executed
            Scripted.endTurn("Where were we?"),
        )

        val outcome = run(llm, "explore", conversation, agent(maxIterations = 2))

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.IterationCap(2), partialText = "", iterations = 2))
        assertThat(executed).containsExactly("look")
        val pending = conversation.messages.last().content.single() as ToolResult
        assertThat(pending.toolUseId).isEqualTo("t2")
        assertThat(pending.isError).isTrue()
        assertThat(pending.content).contains("Not executed", "iteration cap")
        assertThat(events.filterIsInstance<TraceEvent.LoopAborted>()).hasSize(1)

        run(llm, "continue", conversation)

        assertWellFormed(llm.requests.last().messages)
        assertThat(llm.requests.last().messages.last().content.last()).isEqualTo(ContentBlock.Text("continue"))
    }

    @Test
    fun `max_tokens with a truncated tool call does not execute it and keeps the history valid`() {
        val conversation = Conversation()
        val truncated = Scripted.response(StopReason.MaxTokens, ContentBlock.Text("I will"), use("t1", "look"))
        val llm = ScriptedLlmClient(truncated, Scripted.endTurn("Sorry, go on."))

        val outcome = run(llm, "go", conversation)
        run(llm, "and now?", conversation)

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.MaxTokens, partialText = "I will", iterations = 1))
        assertThat(executed).isEmpty()
        assertWellFormed(llm.requests.last().messages)
    }

    @Test
    fun `thinking blocks are replayed byte for byte`() {
        val thinking = ContentBlock.Thinking("The player wants to look; call look.", "c2lnbmF0dXJlLWJ5dGVz==")
        val llm = ScriptedLlmClient(
            Scripted.response(StopReason.ToolUse, thinking, use("t1", "look")),
            Scripted.endTurn("A dark room."),
        )

        run(llm, "look")

        assertThat(llm.requests[1].messages[1].content.first()).isEqualTo(thinking)
    }

    @Test
    fun `an exhausted token budget aborts before calling the model`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("never sent"))

        val outcome = run(llm, "hello", budget = TokenBudget(limit = 1_000) { 1_000 })

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.TokenBudgetExhausted(used = 1_000, limit = 1_000), "", iterations = 0))
        assertThat(llm.requests).isEmpty()
    }

    @Test
    fun `a refusal aborts the turn and the refused response is not kept`() {
        val conversation = Conversation()
        val llm = ScriptedLlmClient(
            Scripted.response(StopReason.Refusal(category = "cyber"), usage = Usage(10, 0)),
            Scripted.endTurn("Back to the dungeon."),
        )

        val outcome = run(llm, "something off", conversation)
        run(llm, "I look at the door", conversation)

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.Refusal("cyber"), "", iterations = 1))
        assertThat(llm.requests.last().messages.single().content)
            .containsExactly(ContentBlock.Text("something off"), ContentBlock.Text("I look at the door"))
    }

    @Test
    fun `an LLM failure aborts the turn and keeps the history valid`() {
        val conversation = Conversation()
        var calls = 0
        val failing = dungeonloop.llm.LlmClient {
            if (calls++ == 0) throw LlmException("Network error") else Scripted.endTurn("Recovered.")
        }

        val outcome = runAgentTurn(agent(), conversation, "hello", failing, { events += it }, TokenBudget.UNLIMITED)
        val next = runAgentTurn(agent(), conversation, "hello again", failing, { events += it }, TokenBudget.UNLIMITED)

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.LlmFailure("Network error"), "", iterations = 1))
        assertThat(next).isInstanceOf(TurnOutcome.Completed::class.java)
        assertWellFormed(conversation.messages)
    }

    @Test
    fun `an unexpected stop reason aborts explicitly`() {
        val llm = ScriptedLlmClient(Scripted.response(StopReason.Other("pause_turn"), ContentBlock.Text("...")))

        val outcome = run(llm, "hm")

        assertThat(outcome).isEqualTo(TurnOutcome.Aborted(AbortReason.UnexpectedStop("pause_turn"), "...", iterations = 1))
    }

    /** What the Messages API requires of a history. */
    private fun assertWellFormed(messages: List<Message>) {
        assertThat(messages.first().role).isEqualTo(Role.USER)
        messages.zipWithNext().forEach { (a, b) -> assertThat(a.role).describedAs("roles alternate").isNotEqualTo(b.role) }
        messages.zipWithNext().filter { (a, _) -> a.role == Role.ASSISTANT }.forEach { (assistant, user) ->
            val useIds = assistant.content.filterIsInstance<ContentBlock.ToolUse>().map { it.id }
            val resultIds = user.content.takeWhile { it is ToolResult }.map { (it as ToolResult).toolUseId }
            assertThat(resultIds).describedAs("every tool_use answered first thing in the next user message").isEqualTo(useIds)
        }
        val lastUses = messages.last().takeIf { it.role == Role.ASSISTANT }?.content?.filterIsInstance<ContentBlock.ToolUse>()
        assertThat(lastUses.orEmpty()).describedAs("no dangling tool_use").isEmpty()
    }

    private val ToolArgs.raw get() = this.input.toString()
}

internal fun emptyObjectSchema() = buildJsonObject { put("type", "object") }
