package dungeonloop.cli

import dungeonloop.llm.Effort
import dungeonloop.llm.LlmClient
import dungeonloop.trace.TracingLlmClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

@SpringBootTest(properties = ["dungeon.repl.enabled=false", "dungeon.trace.dir=build/test-traces"])
class ApplicationContextTest(
    @Autowired private val props: DungeonProperties,
    @Autowired private val llm: LlmClient,
) {
    @Test
    fun `binds application yml and wires the traced client`() {
        assertThat(props.models.gameMaster).isEqualTo("claude-sonnet-5-5")
        assertThat(props.models.cheap).isEqualTo("claude-haiku-5-5")
        assertThat(props.pricing.keys).containsExactlyInAnyOrder("claude-sonnet-5-5", "claude-haiku-5-5")
        assertThat(props.agent.maxIterations).isEqualTo(8)
        assertThat(props.agent.effort).isEqualTo(Effort.MEDIUM)
        assertThat(llm).isInstanceOf(TracingLlmClient::class.java)
    }

    @Test
    fun `prompt caching is on by default and Sonnet has its own cache read price`() {
        assertThat(props.llm.promptCaching).isTrue()
        assertThat(props.pricing.getValue("claude-sonnet-5-5").cacheRead).isEqualTo(0.10)
        assertThat(props.pricing.getValue("claude-haiku-5-5").cacheRead).isNull()
    }
}
