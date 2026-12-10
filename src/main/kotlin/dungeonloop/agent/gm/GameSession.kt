package dungeonloop.agent.gm

import dungeonloop.agent.Conversation
import dungeonloop.domain.Change
import dungeonloop.domain.Dice
import dungeonloop.domain.GameEvent
import dungeonloop.domain.GameState
import dungeonloop.domain.RuleResult
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer

/**
 * One play session: the current (immutable) game state, the GM's conversation and the dice.
 * The state only changes through [apply], i.e. through a domain rule that succeeded.
 */
class GameSession(initial: GameState, val dice: Dice, private val tracer: Tracer) {
    var state: GameState = initial
        private set

    val conversation = Conversation()

    fun apply(result: RuleResult<Change>): RuleResult<Change> {
        if (result is RuleResult.Ok) {
            state = result.value.state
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
}
