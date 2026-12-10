package dungeonloop.domain

/** Facts about state changes that actually happened. */
sealed interface GameEvent {
    data class Moved(val from: LocationId, val to: LocationId) : GameEvent
    data class ItemTaken(val item: ItemId, val from: LocationId) : GameEvent
    data class ItemUsed(val item: ItemId, val target: String?, val effect: String) : GameEvent
    data class ItemGiven(val item: ItemId, val npc: NpcId) : GameEvent
    data class HpChanged(val old: Int, val new: Int, val reason: String) : GameEvent
    data class FlagSet(val key: String, val value: String) : GameEvent

    /** A side area joined the world (Phase 3: spawn_side_quest), connected to [anchor]. */
    data class AreaAdded(
        val anchor: LocationId,
        val locations: List<LocationId>,
        val items: List<ItemId>,
        val npcs: List<NpcId>,
    ) : GameEvent
}
