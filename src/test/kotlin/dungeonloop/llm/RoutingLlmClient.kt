package dungeonloop.llm

import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Test fake: answers each request with route(request) and records it. Safe for concurrent calls
 * (parallel workflow steps). complete() is deliberately NOT synchronized: a route may block until
 * its sibling calls arrive, which would deadlock if the calls were serialised.
 */
class RoutingLlmClient(private val route: (LlmRequest) -> LlmResponse) : LlmClient {
    private val received = ConcurrentLinkedQueue<LlmRequest>()

    /** Every request received, in arrival order (a read-only, weakly consistent view). */
    val requests: Collection<LlmRequest> = Collections.unmodifiableCollection(received)

    override fun complete(request: LlmRequest): LlmResponse {
        received += request
        return route(request)
    }
}
