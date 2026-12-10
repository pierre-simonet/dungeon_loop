package dungeonloop.agent.gm

import dungeonloop.agent.Conversation
import dungeonloop.domain.Change
import dungeonloop.domain.Dice
import dungeonloop.domain.GameEvent
import dungeonloop.domain.GameState
import dungeonloop.domain.RuleResult
import dungeonloop.i18n.Language
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer

/**
 * One play session: the current (immutable) game state, the GM's conversation and the dice.
 * The state only changes through [apply], i.e. through a domain rule that succeeded.
 * [language] is the story's language, fixed for the session: every prompt that writes for the player follows it.
 */
class GameSession(initial: GameState, val dice: Dice, val language: Language = Language.EN, private val tracer: Tracer) {
    var state: GameState = initial
        private set

    val conversation = Conversation()

    private val log = mutableListOf<GameEvent>()

    /** Every state change of the session, in order. The rules lawyer compares a turn's slice with its narration. */
    val events: List<GameEvent> get() = log.toList()

    fun apply(result: RuleResult<Change>): RuleResult<Change> {
        if (result is RuleResult.Ok) {
            state = result.value.state
            log += result.value.event
            tracer.record(result.value.event.toTrace())
        }
        return result
    }
}

fun GameEvent.toTrace(): TraceEvent.StateChanged = when (this) {
    is GameEvent.Moved -> TraceEvent.StateChanged("moved", "$from -> $to")
    is GameEvent.ItemTaken -> TraceEvent.StateChanged("item_taken", "$item (from $from)")
    is GameEvent.ItemUsed -> TraceEvent.StateChanged("item_used", "$item${target?.let { " on '$it'" }.orEmpty()}: $effect")
    is GameEvent.ItemGiven -> TraceEvent.StateChanged("item_given", "$item -> $npc")
    is GameEvent.HpChanged -> TraceEvent.StateChanged("hp_changed", "$old -> $new ($reason)")
    is GameEvent.FlagSet -> TraceEvent.StateChanged("flag_set", "$key=$value")
    is GameEvent.AreaAdded -> TraceEvent.StateChanged(
        "area_added",
        "${locations.joinToString()} (from $anchor)${if (items.isEmpty()) "" else ", items ${items.joinToString()}"}" +
            if (npcs.isEmpty()) "" else ", npcs ${npcs.joinToString()}",
    )
}
