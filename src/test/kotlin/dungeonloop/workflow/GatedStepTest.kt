package dungeonloop.workflow

import dungeonloop.agent.TokenBudget
import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.Message
import dungeonloop.llm.Role
import dungeonloop.llm.Scripted
import dungeonloop.llm.ScriptedLlmClient
import dungeonloop.llm.StopReason
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class GatedStepTest {

    private val events = mutableListOf<TraceEvent>()
    private val tracer = Tracer { events += it }

    /** The step under test: return {"n": <even number>}. */
    private fun run(llm: LlmClient, maxRetries: Int = 2, budget: TokenBudget = TokenBudget.UNLIMITED) = runGatedStep(
        caller = CallSite("test.step"),
        prompt = "Give me an even number",
        maxRetries = maxRetries,
        llm = llm,
        tracer = tracer,
        budget = budget,
        request = { site, messages -> LlmRequest(site, "model", "system", messages, maxTokens = 100) },
        parse = { text -> Json.parseToJsonElement(text).jsonObject.getValue("n").jsonPrimitive.int },
        validate = { n -> if (n % 2 == 0) emptyList() else listOf("$n is odd: return an even number.") },
    )

    private val gates get() = events.filterIsInstance<TraceEvent.GateChecked>()

    @Test
    fun `passes on the first attempt`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("""{"n":4}"""))

        val result = run(llm)

        assertThat(result).isEqualTo(StepResult.Passed(4, attempts = 1))
        assertThat(llm.requests.single().caller).isEqualTo(CallSite("test.step", iteration = 1))
        assertThat(gates.single().errors).isEmpty()
    }

    @Test
    fun `a gate failure is retried with the answer and the errors appended to the conversation`() {
        val first = Scripted.response(StopReason.EndTurn, ContentBlock.Thinking("odd?", "sig"), ContentBlock.Text("""{"n":3}"""))
        val llm = ScriptedLlmClient(first, Scripted.endTurn("""{"n":8}"""))

        val result = run(llm)

        assertThat(result).isEqualTo(StepResult.Passed(8, attempts = 2))
        val retry = llm.requests[1]
        assertThat(retry.caller.iteration).isEqualTo(2)
        assertThat(retry.messages).hasSize(3)
        assertThat(retry.messages[0]).isEqualTo(Message.user("Give me an even number"))
        // The assistant answer is replayed verbatim, thinking block included.
        assertThat(retry.messages[1]).isEqualTo(Message(Role.ASSISTANT, first.content))
        assertThat((retry.messages[2].content.single() as ContentBlock.Text).text)
            .contains("failed validation", "- 3 is odd: return an even number.")
        assertThat(gates.map { it.errors }).containsExactly(listOf("3 is odd: return an even number."), emptyList())
    }

    @Test
    fun `gives up after max retries with the last errors`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("""{"n":1}"""), Scripted.endTurn("""{"n":3}"""), Scripted.endTurn("""{"n":5}"""))

        val result = run(llm, maxRetries = 2)

        assertThat(result).isInstanceOf(StepResult.Failed::class.java)
        result as StepResult.Failed
        assertThat(result.attempts).isEqualTo(3)
        assertThat(result.errors).containsExactly("5 is odd: return an even number.")
        assertThat(llm.requests).hasSize(3)
    }

    @Test
    fun `invalid JSON is a gate error, so it is retried`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("not json"), Scripted.endTurn("""{"n":2}"""))

        val result = run(llm)

        assertThat(result).isEqualTo(StepResult.Passed(2, attempts = 2))
        assertThat(gates.first().errors.single()).startsWith("Your answer is not valid JSON")
    }

    @Test
    fun `a refusal fails the step at once, without a retry`() {
        val llm = ScriptedLlmClient(Scripted.response(StopReason.Refusal("cyber")))

        val result = run(llm)

        assertThat(result).isEqualTo(StepResult.Failed("the model stopped with a refusal (cyber)", emptyList(), attempts = 1))
        assertThat(gates).isEmpty()
    }

    @Test
    fun `max_tokens fails the step at once`() {
        val llm = ScriptedLlmClient(Scripted.response(StopReason.MaxTokens, ContentBlock.Text("""{"n":""")))

        val result = run(llm) as StepResult.Failed

        assertThat(result.reason).contains("max_tokens")
        assertThat(llm.requests).hasSize(1)
    }

    @Test
    fun `an API failure becomes a failed step, not an exception`() {
        val llm = LlmClient { throw LlmException("Network error talking to the API") }

        val result = run(llm)

        assertThat(result).isEqualTo(StepResult.Failed("LLM call failed: Network error talking to the API", emptyList(), attempts = 1))
    }

    @Test
    fun `an exhausted token budget stops before calling the model`() {
        val llm = ScriptedLlmClient()

        val result = run(llm, budget = TokenBudget(100) { 100 }) as StepResult.Failed

        assertThat(result.reason).contains("budget")
        assertThat(result.attempts).isZero()
        assertThat(llm.requests).isEmpty()
    }
}
