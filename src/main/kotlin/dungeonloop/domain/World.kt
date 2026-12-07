package dungeonloop.domain

/** The adventure: a graph of locations plus the items and NPCs placed in it. Immutable. */
data class World(
    val title: String,
    val intro: String,
    val start: LocationId,
    val goal: QuestGoal,
    val locations: Map<LocationId, Location>,
    val items: Map<ItemId, Item>,
    val npcs: Map<NpcId, Npc>,
) {
    fun location(id: LocationId): Location =
        locations[id] ?: error("World invariant broken: unknown location '$id'")

    fun replace(location: Location): World = copy(locations = locations + (location.id to location))
}

data class Location(
    val id: LocationId,
    val name: String,
    val description: String,
    val exits: List<Exit>,
    val items: Set<ItemId> = emptySet(),
    val npcs: Set<NpcId> = emptySet(),
) {
    fun exitTo(to: LocationId): Exit? = exits.firstOrNull { it.to == to }
}

data class Exit(val to: LocationId, val locked: Boolean = false)

data class Item(
    val id: ItemId,
    val name: String,
    val description: String,
    val use: ItemUse? = null,
)

/** What using an item does mechanically. Items without a `use` can still be used, for flavour only. */
sealed interface ItemUse {
    /** Unlocks the exit between [from] and [to] (both directions). Usable only at one of the two ends. */
    data class UnlockExit(val from: LocationId, val to: LocationId) : ItemUse

    /** Restores HP; the item is consumed. */
    data class Heal(val amount: Int) : ItemUse

    /** Sets a quest flag. */
    data class SetFlag(val key: String, val value: String) : ItemUse
}

data class Npc(
    val id: NpcId,
    val name: String,
    val persona: String,
    val facts: List<String>,
)

/** The quest is complete when the player holds [item] while standing in [location]. */
data class QuestGoal(val description: String, val item: ItemId, val location: LocationId)
