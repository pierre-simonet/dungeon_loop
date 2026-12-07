package dungeonloop.domain

import kotlin.random.Random

data class DiceRoll(val notation: String, val rolls: List<Int>, val modifier: Int) {
    val total: Int get() = rolls.sum() + modifier
}

/** All randomness in the game comes from here, never from the model. Seedable for replays and benches. */
class Dice(private val random: Random) {

    fun roll(notation: String): RuleResult<DiceRoll> {
        val match = NOTATION.matchEntire(notation.replace(" ", "").lowercase())
            ?: return violated(RuleViolation.InvalidDice(notation, "not in NdM+K form"))
        val (countText, sidesText, modifierText) = match.destructured
        val count = if (countText.isEmpty()) 1 else countText.toIntOrNull()
        val sides = sidesText.toIntOrNull()
        val modifier = if (modifierText.isEmpty()) 0 else modifierText.toIntOrNull()

        return when {
            count == null || count !in 1..MAX_DICE ->
                violated(RuleViolation.InvalidDice(notation, "dice count must be 1-$MAX_DICE"))
            sides == null || sides !in 2..MAX_SIDES ->
                violated(RuleViolation.InvalidDice(notation, "sides must be 2-$MAX_SIDES"))
            modifier == null || modifier !in -MAX_MODIFIER..MAX_MODIFIER ->
                violated(RuleViolation.InvalidDice(notation, "modifier must be between -$MAX_MODIFIER and $MAX_MODIFIER"))
            else -> ok(DiceRoll(notation.trim(), List(count) { random.nextInt(1, sides + 1) }, modifier))
        }
    }

    companion object {
        const val MAX_DICE = 20
        const val MAX_SIDES = 100
        const val MAX_MODIFIER = 100
        private val NOTATION = Regex("^(\\d{0,3})d(\\d{1,4})([+-]\\d{1,4})?$")

        fun seeded(seed: Long) = Dice(Random(seed))
        fun unseeded() = Dice(Random.Default)
    }
}
