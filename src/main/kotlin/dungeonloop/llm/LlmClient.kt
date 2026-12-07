package dungeonloop.llm

/** The port: one request in, one response out. No loops, no tool execution. */
fun interface LlmClient {
    /** @throws LlmException when the call fails (network, auth, rate limit, unexpected payload). */
    fun complete(request: LlmRequest): LlmResponse
}

class LlmException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
