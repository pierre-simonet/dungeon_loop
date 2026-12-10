package dungeonloop.agent.gm

import dungeonloop.agent.TurnOutcome

/**
 * Plays one player turn on a [GameSession]. Two implementations (Phase 3): the agent-loop Game
 * Master (the model drives, through tools) and the workflow Game Master (the code drives).
 */
interface GameEngine {
    /** "agent" or "workflow": shown in the trace, /stats and the bench. */
    val name: String
    val session: GameSession

    fun play(input: String): TurnOutcome

    /** One correction after the rules lawyer found the narration inconsistent with the state changes. */
    fun correct(critique: String): TurnOutcome
}
