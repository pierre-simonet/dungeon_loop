package dungeonloop.domain

/**
 * A state change someone asks for (the workflow engine's resolver, Phase 3). It is a command, not a
 * fact: [GameState.apply] runs it through the matching rule, which may refuse it.
 */
sealed interface Action {
    data class Move(val to: LocationId) : Action
    data class Take(val item: ItemId) : Action
    data class Use(val item: ItemId, val target: String?) : Action
    data class Give(val item: ItemId, val npc: NpcId) : Action
    data class ChangeHp(val delta: Int, val reason: String) : Action
    data class SetFlag(val key: String, val value: String) : Action
}

/** Runs [action] through the rule of the same name: no other way to change the state. */
fun GameState.apply(action: Action): RuleResult<Change> = when (action) {
    is Action.Move -> move(action.to)
    is Action.Take -> take(action.item)
    is Action.Use -> use(action.item, action.target)
    is Action.Give -> give(action.item, action.npc)
    is Action.ChangeHp -> changeHp(action.delta, action.reason)
    is Action.SetFlag -> setFlag(action.key, action.value)
}

/** A short form for traces and prompts, e.g. "take lantern" or "change_hp -3 (goblin bite)". */
fun Action.describe(): String = when (this) {
    is Action.Move -> "move $to"
    is Action.Take -> "take $item"
    is Action.Use -> "use $item${target?.let { " on '$it'" }.orEmpty()}"
    is Action.Give -> "give $item to $npc"
    is Action.ChangeHp -> "change_hp ${if (delta > 0) "+$delta" else "$delta"} ($reason)"
    is Action.SetFlag -> "set_flag $key=$value"
}
