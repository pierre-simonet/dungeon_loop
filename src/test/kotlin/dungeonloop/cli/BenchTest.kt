package dungeonloop.cli

import dungeonloop.benchArgs
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BenchTest {

    @Test
    fun `a scenario has one input per line, comments and blank lines are skipped`() {
        val scenario = parseScenario(
            """
            # A comment
            # world: haunted-lighthouse
            I look around

              What am I carrying?
            """.trimIndent(),
        )

        assertThat(scenario).isEqualTo(Scenario("haunted-lighthouse", listOf("I look around", "What am I carrying?")))
    }

    @Test
    fun `the world defaults to the built-in adventure`() {
        assertThat(parseScenario("I look around").world).isEqualTo("sample")
    }

    @Test
    fun `--bench FILE becomes the bench property and turns the REPL off`() {
        assertThat(benchArgs(arrayOf("--bench", "scenarios/moonstone.txt", "--dungeon.dice-seed=7")))
            .containsExactly("--dungeon.dice-seed=7", "--dungeon.bench.scenario=scenarios/moonstone.txt", "--dungeon.repl.enabled=false")
    }

    @Test
    fun `--bench=FILE works too`() {
        assertThat(benchArgs(arrayOf("--bench=scenarios/moonstone.txt")))
            .containsExactly("--dungeon.bench.scenario=scenarios/moonstone.txt", "--dungeon.repl.enabled=false")
    }

    @Test
    fun `without --bench the arguments are untouched`() {
        val args = arrayOf("--dungeon.trace.level=full")
        assertThat(benchArgs(args)).isSameAs(args)
    }
}
