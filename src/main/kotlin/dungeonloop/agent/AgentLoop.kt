package dungeonloop.agent

import dungeonloop.llm.CallSite
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.StopReason
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer

/**
 * The agent loop. The model is in charge: it decides which tools to call, looks at the results,
 * and decides when it is done. Our code executes the tools it asks for and enforces guardrails.
 *
 * One call = one player turn. [conversation] holds the whole session and is only ever appended to.
 */
fun runAgentTurn(
    agent: AgentSpec,
    conversation: Conversation,
    input: String,
    llm: LlmClient,
    tracer: Tracer,
    budget: TokenBudget,
): TurnOutcome {
    conversation.appendUserText(input)

    for (iteration in 1..agent.maxIterations) {
        val caller = CallSite(agent.name, iteration)
        fun abort(reason: AbortReason, response: LlmResponse? = null, calls: Int = iteration): TurnOutcome.Aborted {
            tracer.record(TraceEvent.LoopAborted(caller, reason.description))
            return TurnOutcome.Aborted(reason, response?.text.orEmpty(), calls)
        }

        // Guardrail: the session token budget, checked before every call.
        if (budget.isExhausted()) {
            return abort(AbortReason.TokenBudgetExhausted(budget.usedTokens(), budget.limit), calls = iteration - 1)
        }

        // 1. Send the system prompt, the whole history and the tool definitions.
        val response = try {
            llm.complete(request(agent, conversation, caller))
        } catch (e: LlmException) {
            return abort(AbortReason.LlmFailure(e.message ?: "unknown error"))
        }

        when (val stop = response.stopReason) {
            // 2. The model wants tools.
            StopReason.ToolUse -> {
                // Guardrail: the last allowed call may not trigger more work.
                if (iteration == agent.maxIterations) {
                    closeWithoutRunning(conversation, response, AbortReason.IterationCap(agent.maxIterations))
                    return abort(AbortReason.IterationCap(agent.maxIterations), response)
                }
                // Keep the assistant message verbatim: thinking, text and every tool_use block.
                conversation.appendAssistant(response.content)
                // Run every tool_use, in order. They change the same game state, so never concurrently.
                val results = response.toolUses.map { use ->
                    agent.tools.execute(use).also { tracer.record(TraceEvent.ToolExecuted(caller, use, it)) }
                }
                // All results go back in ONE user message, matched by tool_use_id. Then loop.
                conversation.appendToolResults(results)
            }

            // 3. The model is done: its text is the narration.
            StopReason.EndTurn -> {
                conversation.appendAssistant(response.content)
                return TurnOutcome.Completed(response.text, iteration)
            }

            // 4. Every other stop reason ends the turn explicitly.
            StopReason.MaxTokens -> {
                closeWithoutRunning(conversation, response, AbortReason.MaxTokens)
                return abort(AbortReason.MaxTokens, response)
            }
            is StopReason.Refusal -> return abort(AbortReason.Refusal(stop.category), response) // refused output is not kept
            is StopReason.Other -> {
                closeWithoutRunning(conversation, response, AbortReason.UnexpectedStop(stop.raw))
                return abort(AbortReason.UnexpectedStop(stop.raw), response)
            }
        }
    }
    error("unreachable: the last iteration always returns")
}

private fun request(agent: AgentSpec, conversation: Conversation, caller: CallSite) = LlmRequest(
    caller = caller,
    model = agent.model,
    system = agent.systemPrompt,
    messages = conversation.messages,
    tools = agent.tools.specs,
    maxTokens = agent.maxTokens,
    effort = agent.effort,
    thinkingDisplay = agent.thinkingDisplay,
)

/**
 * Keeps the response in the history (append-only) but answers each of its tool calls with an
 * error instead of running it, so that the next turn starts from a valid conversation.
 */
private fun closeWithoutRunning(conversation: Conversation, response: LlmResponse, reason: AbortReason) {
    conversation.appendAssistant(response.content)
    val uses = response.toolUses
    if (uses.isNotEmpty()) {
        conversation.appendToolResults(
            uses.map { ContentBlock.ToolResult(it.id, "Not executed: turn aborted by the harness (${reason.description}).", isError = true) },
        )
    }
}
