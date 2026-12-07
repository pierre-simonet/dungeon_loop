package dungeonloop.trace

import dungeonloop.llm.LlmClient
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse

/**
 * Decorator that makes every LLM call observable: latency, usage, estimated cost.
 * The app only ever gets this client, so no call can bypass the trace.
 */
class TracingLlmClient(
    private val delegate: LlmClient,
    private val tracer: Tracer,
    private val prices: PriceTable,
    private val nanoTime: () -> Long = System::nanoTime,
) : LlmClient {

    override fun complete(request: LlmRequest): LlmResponse {
        val start = nanoTime()
        val response = try {
            delegate.complete(request)
        } catch (e: LlmException) {
            tracer.record(TraceEvent.LlmCallFailed(request.caller, request.model, e.message ?: "unknown error", elapsedMs(start)))
            throw e
        }
        // Priced by the model that actually answered, not the one we asked for.
        val cost = prices.cost(response.model, response.usage)
        tracer.record(TraceEvent.LlmCallCompleted(request.caller, request, response, elapsedMs(start), cost))
        return response
    }

    private fun elapsedMs(start: Long) = (nanoTime() - start) / 1_000_000
}
