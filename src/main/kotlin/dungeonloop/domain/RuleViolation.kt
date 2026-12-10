package dungeonloop.domain

/**
 * Why a requested change was refused. Each violation carries the data needed for a helpful
 * message (valid exits, visible items...), so whoever asked can correct itself.
 */
sealed interface RuleViolation {
    val message: String

    data class GameIsOver(val reason: String) : RuleViolation {
        override val message get() = "The game is over ($reason). No further actions are possible."
    }

    data class UnknownLocation(val location: LocationId, val known: List<LocationId>) : RuleViolation {
        override val message get() = "Unknown location '$location'. Known locations: ${known.joinToString()}."
    }

    data class AlreadyThere(val location: LocationId) : RuleViolation {
        override val message get() = "The player is already in '$location'."
    }

    data class NotAdjacent(val from: LocationId, val to: LocationId, val exits: List<LocationId>) : RuleViolation {
        override val message get() =
            "'$to' is not adjacent to '$from'. Exits from '$from': ${exits.joinToString().ifEmpty { "none" }}."
    }

    data class ExitLocked(val from: LocationId, val to: LocationId) : RuleViolation {
        override val message get() = "The way from '$from' to '$to' is locked."
    }

    data class UnknownItem(val item: ItemId) : RuleViolation {
        override val message get() = "There is no item called '$item' in this world."
    }

    data class ItemNotHere(val item: ItemId, val location: LocationId, val visible: List<ItemId>) : RuleViolation {
        override val message get() =
            "Item '$item' is not in '$location'. Items here: ${visible.joinToString().ifEmpty { "none" }}."
    }

    data class ItemNotInInventory(val item: ItemId, val inventory: List<ItemId>) : RuleViolation {
        override val message get() =
            "The player does not carry '$item'. Inventory: ${inventory.joinToString().ifEmpty { "empty" }}."
    }

    data class NotUsableHere(val item: ItemId, val location: LocationId, val usableAt: List<LocationId>) : RuleViolation {
        override val message get() =
            "'$item' has no effect in '$location'. It can be used in: ${usableAt.joinToString()}."
    }

    data class QuestItemNeeded(val item: ItemId) : RuleViolation {
        override val message get() =
            "'$item' is needed for the quest and cannot be given away. Keep it and bring it to the quest's goal location instead."
    }

    data class InvalidHpDelta(val delta: Int) : RuleViolation {
        override val message get() = "HP delta $delta is invalid: it must be non-zero and between -$MAX_HP_DELTA and $MAX_HP_DELTA."
    }

    data class InvalidFlag(val key: String, val reason: String) : RuleViolation {
        override val message get() = "Invalid quest flag '$key': $reason."
    }

    data class UnknownNpc(val npc: NpcId, val present: List<NpcId>) : RuleViolation {
        override val message get() =
            "There is no NPC called '$npc'. NPCs here: ${present.joinToString().ifEmpty { "none" }}."
    }

    data class NpcNotHere(val npc: NpcId, val location: LocationId, val present: List<NpcId>) : RuleViolation {
        override val message get() =
            "NPC '$npc' is not in '$location'. NPCs here: ${present.joinToString().ifEmpty { "none" }}."
    }

    data class InvalidDice(val notation: String, val reason: String) : RuleViolation {
        override val message get() = "Invalid dice notation '$notation': $reason. Use NdM+K, e.g. 1d20+2 or 3d6."
    }

    /** A new area (see [addArea]) that cannot join the world. [errors] each say what is wrong and how to fix it. */
    data class AreaRejected(val errors: List<String>) : RuleViolation {
        override val message get() = "The new area was rejected. Fix every problem:\n" + errors.joinToString("\n") { "- $it" }
    }

    companion object {
        const val MAX_HP_DELTA = 100
    }
}
