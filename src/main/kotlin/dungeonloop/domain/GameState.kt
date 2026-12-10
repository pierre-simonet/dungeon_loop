package dungeonloop.domain

import dungeonloop.domain.RuleViolation.Companion.MAX_HP_DELTA

/**
 * Aggregate root of the game. Immutable: every rule validates the request and returns either
 * a [Change] (new state + event) or a [RuleViolation]. Nothing else may change the state.
 */
data class GameState(
    val world: World,
    val player: Player,
    val flags: Map<String, String> = emptyMap(),
) {
    val currentLocation: Location get() = world.location(player.location)

    val isQuestComplete: Boolean
        get() = world.goal.item in player.inventory && player.location == world.goal.location

    val isOver: Boolean get() = player.isDead || isQuestComplete

    fun move(to: LocationId): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        if (to !in world.locations) return violated(RuleViolation.UnknownLocation(to, world.locations.keys.toList()))
        if (to == player.location) return violated(RuleViolation.AlreadyThere(to))
        val here = currentLocation
        val exit = here.exitTo(to)
            ?: return violated(RuleViolation.NotAdjacent(here.id, to, here.exits.map { it.to }))
        if (exit.locked) return violated(RuleViolation.ExitLocked(here.id, to))
        return ok(Change(copy(player = player.copy(location = to)), GameEvent.Moved(here.id, to)))
    }

    fun take(item: ItemId): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        if (item !in world.items) return violated(RuleViolation.UnknownItem(item))
        val here = currentLocation
        if (item !in here.items) return violated(RuleViolation.ItemNotHere(item, here.id, here.items.toList()))
        val next = copy(
            world = world.replace(here.copy(items = here.items - item)),
            player = player.copy(inventory = player.inventory + item),
        )
        return ok(Change(next, GameEvent.ItemTaken(item, here.id)))
    }

    fun use(item: ItemId, target: String?): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        val definition = world.items[item] ?: return violated(RuleViolation.UnknownItem(item))
        if (item !in player.inventory) {
            return violated(RuleViolation.ItemNotInInventory(item, player.inventory.toList()))
        }
        fun used(state: GameState, effect: String) = ok(Change(state, GameEvent.ItemUsed(item, target, effect)))

        return when (val use = definition.use) {
            null -> used(this, "no mechanical effect")
            is ItemUse.Heal -> {
                val healed = (player.hp + use.amount).coerceAtMost(player.maxHp)
                used(
                    copy(player = player.copy(hp = healed, inventory = player.inventory - item)),
                    "healed ${player.hp} -> $healed HP, item consumed",
                )
            }
            is ItemUse.SetFlag -> used(copy(flags = flags + (use.key to use.value)), "set flag ${use.key}=${use.value}")
            is ItemUse.UnlockExit -> {
                val ends = listOf(use.from, use.to)
                if (player.location !in ends) {
                    return violated(RuleViolation.NotUsableHere(item, player.location, ends))
                }
                val unlocked = world
                    .replace(world.location(use.from).unlock(use.to))
                    .let { it.replace(it.location(use.to).unlock(use.from)) }
                used(copy(world = unlocked), "unlocked the way ${use.from} <-> ${use.to}")
            }
        }
    }

    /** Hands an inventory item to an NPC who is here (bribe, trade, gift). The item leaves play. */
    fun give(item: ItemId, npc: NpcId): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        if (item !in player.inventory) {
            return violated(RuleViolation.ItemNotInInventory(item, player.inventory.toList()))
        }
        npcHere(npc).let { if (it is RuleResult.Violated) return it }
        if (item == world.goal.item) return violated(RuleViolation.QuestItemNeeded(item))
        return ok(Change(copy(player = player.copy(inventory = player.inventory - item)), GameEvent.ItemGiven(item, npc)))
    }

    fun changeHp(delta: Int, reason: String): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        if (delta == 0 || delta !in -MAX_HP_DELTA..MAX_HP_DELTA) return violated(RuleViolation.InvalidHpDelta(delta))
        val newHp = (player.hp + delta).coerceIn(0, player.maxHp)
        return ok(Change(copy(player = player.copy(hp = newHp)), GameEvent.HpChanged(player.hp, newHp, reason)))
    }

    fun setFlag(key: String, value: String): RuleResult<Change> {
        gameOver()?.let { return violated(it) }
        if (!FLAG_KEY.matches(key)) {
            return violated(RuleViolation.InvalidFlag(key, "keys are snake_case, 1-40 chars, starting with a letter"))
        }
        if (value.isBlank() || value.length > MAX_FLAG_VALUE) {
            return violated(RuleViolation.InvalidFlag(key, "value must be 1-$MAX_FLAG_VALUE characters"))
        }
        return ok(Change(copy(flags = flags + (key to value)), GameEvent.FlagSet(key, value)))
    }

    /** Read-only rule: talking requires the NPC to be in the player's location. */
    fun npcHere(npc: NpcId): RuleResult<Npc> {
        val here = currentLocation
        val definition = world.npcs[npc] ?: return violated(RuleViolation.UnknownNpc(npc, here.npcs.toList()))
        if (npc !in here.npcs) return violated(RuleViolation.NpcNotHere(npc, here.id, here.npcs.toList()))
        return ok(definition)
    }

    private fun gameOver(): RuleViolation? = when {
        player.isDead -> RuleViolation.GameIsOver("the player is dead")
        isQuestComplete -> RuleViolation.GameIsOver("the quest is complete")
        else -> null
    }

    companion object {
        private val FLAG_KEY = Regex("^[a-z][a-z0-9_]{0,39}$")
        private const val MAX_FLAG_VALUE = 100

        fun start(world: World, maxHp: Int = 20): GameState =
            GameState(world, Player(location = world.start, hp = maxHp, maxHp = maxHp))
    }
}

private fun Location.unlock(to: LocationId): Location =
    copy(exits = exits.map { if (it.to == to) it.copy(locked = false) else it })
