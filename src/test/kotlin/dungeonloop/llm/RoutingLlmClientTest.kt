package dungeonloop.llm

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RoutingLlmClientTest {

    private fun request(caller: CallSite) = LlmRequest(caller, "claude-sonnet-5-5", "system", listOf(Message.user("hi")), maxTokens = 100)

    @Test
    fun `answers each request with its route and records it`() {
        val client = RoutingLlmClient { Scripted.json("""{"component":"${it.caller.component}"}""") }

        val map = client.complete(request(CallSite("forge.map", 1)))
        val critic = client.complete(request(CallSite("forge.critic", 1)))

        assertThat(map.text).isEqualTo("""{"component":"forge.map"}""")
        assertThat(map.stopReason).isEqualTo(StopReason.EndTurn)
        assertThat(critic.text).isEqualTo("""{"component":"forge.critic"}""")
        assertThat(client.requests.map { it.caller.component }).containsExactly("forge.map", "forge.critic")
    }

    @Test
    fun `lets N calls be inside complete at the same time`() {
        val n = 8
        val allInside = CountDownLatch(n)
        val client = RoutingLlmClient { request ->
            allInside.countDown()
            // await() returns false on timeout: only true if all N calls reached this point together.
            check(allInside.await(10, TimeUnit.SECONDS)) { "${request.caller.detail} waited alone: calls were serialised" }
            Scripted.json("""{"npc":"${request.caller.detail}"}""")
        }
        val pool = Executors.newFixedThreadPool(n)
        try {
            val futures = (1..n).map { i -> pool.submit<LlmResponse> { client.complete(request(CallSite("forge.persona", detail = "npc$i"))) } }

            val answers = futures.map { it.get(20, TimeUnit.SECONDS).text }

            assertThat(answers).containsExactlyElementsOf((1..n).map { """{"npc":"npc$it"}""" })
            assertThat(client.requests).hasSize(n)
            assertThat(client.requests.map { it.caller.detail }).containsExactlyInAnyOrderElementsOf((1..n).map { "npc$it" })
        } finally {
            pool.shutdownNow()
        }
    }
}
