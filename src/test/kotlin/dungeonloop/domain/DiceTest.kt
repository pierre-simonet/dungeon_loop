package dungeonloop.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class DiceTest {

    @Test
    fun `the same seed gives the same rolls`() {
        val a = List(10) { Dice.seeded(42).roll("3d6").ok() }
        val b = List(10) { Dice.seeded(42).roll("3d6").ok() }

        assertThat(a).isEqualTo(b)
    }

    @Test
    fun `parses count, sides and modifier`() {
        val roll = Dice.seeded(1).roll("2d20+3").ok()

        assertThat(roll.rolls).hasSize(2).allSatisfy { assertThat(it).isBetween(1, 20) }
        assertThat(roll.modifier).isEqualTo(3)
        assertThat(roll.total).isEqualTo(roll.rolls.sum() + 3)
    }

    @Test
    fun `count defaults to one and modifiers can be negative`() {
        val roll = Dice.seeded(1).roll(" D6 - 1 ").ok()

        assertThat(roll.rolls).hasSize(1)
        assertThat(roll.modifier).isEqualTo(-1)
    }

    @Test
    fun `every face can come up and nothing else does`() {
        val dice = Dice.seeded(7)
        val faces = List(600) { dice.roll("1d6").ok().rolls.single() }.toSet()

        assertThat(faces).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "abc", "d", "0d6", "21d6", "1d1", "1d1000", "1d20+500", "1d20*2", "2d6+1d4"])
    fun `rejects invalid or out-of-bounds notation`(notation: String) {
        assertThat(Dice.seeded(1).roll(notation).violation()).isInstanceOf(RuleViolation.InvalidDice::class.java)
    }
}
