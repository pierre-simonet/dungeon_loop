package dungeonloop.domain

/** Every rule returns either a value or a typed violation. Rules never throw for a player mistake. */
sealed interface RuleResult<out T> {
    data class Ok<out T>(val value: T) : RuleResult<T>
    data class Violated(val violation: RuleViolation) : RuleResult<Nothing>
}

/** A successful state change: the new state and what happened. */
data class Change(val state: GameState, val event: GameEvent)

internal fun <T> ok(value: T): RuleResult<T> = RuleResult.Ok(value)
internal fun violated(violation: RuleViolation): RuleResult<Nothing> = RuleResult.Violated(violation)
