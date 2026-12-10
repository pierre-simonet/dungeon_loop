package dungeonloop.play

import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.gm.GameEngine
import dungeonloop.agent.gm.GameSession
import dungeonloop.domain.Dice
import dungeonloop.domain.TestWorld
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.lawyer.LawyerSettings
import dungeonloop.workflow.lawyer.RulesLawyer
import dungeonloop.workflow.routing.Route
import dungeonloop.workflow.routing.Router
import dungeonloop.workflow.routing.RouterSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TurnPipelineTest {

    private val events = mutableListOf<TraceEvent>()
    private val tracer = Tracer { events += it }

    /** An engine whose turn takes the key (a real state change) and narrates [narration]. */
    private inner class FakeEngine(private val narration: String) : GameEngine {
        override val name = "fake"
        override val session = GameSession(TestWorld.start(), Dice.seeded(1), tracer = tracer)
        val inputs = mutableListOf<String>()
        val critiques = mutableListOf<String>()

        override fun play(input: String): TurnOutcome {
            inputs += input
            session.apply(session.state.move(TestWorld.CELLAR))
            return TurnOutcome.Completed(narration, iterations = 2)
        }

        override fun correct(critique: String): TurnOutcome {
            critiques += critique
            return TurnOutcome.Completed("You stand in the cellar, empty-handed.", iterations = 1)
        }
    }

    private var route = """{"route":"ACTION","reason":"the character acts","reply":""}"""
    private var verdict = """{"consistent":true,"issues":[]}"""

    private val llm = RoutingLlmClient { request -> answer(request) }

    private fun answer(request: LlmRequest): LlmResponse = when (request.caller.component) {
        "router" -> Scripted.json(route)
        "lawyer" -> Scripted.json(verdict)
        else -> error("unexpected ${request.caller}")
    }

    private fun pipeline(mode: LawyerMode = LawyerMode.CORRECT, routing: Boolean = true) = TurnPipeline(
        router = if (routing) Router(llm, tracer, TokenBudget.UNLIMITED, RouterSettings(model = "cheap")) else null,
        lawyer = RulesLawyer(llm, tracer, TokenBudget.UNLIMITED, LawyerSettings(model = "cheap")),
        tracer = tracer,
        lawyerMode = mode,
    )

    private fun calls(component: String) = llm.requests.count { it.caller.component == component }

    @Test
    fun `a META question is answered by the router, without an engine turn`() {
        route = """{"route":"META","reason":"inventory question","reply":"You carry nothing."}"""
        val engine = FakeEngine("unused")

        val result = pipeline().play("What am I carrying?", engine)

        assertThat(result).isEqualTo(PlayResult.Answered(Route.META, "You carry nothing."))
        assertThat(engine.inputs).isEmpty()
        assertThat(calls("lawyer")).isZero()
    }

    @Test
    fun `an ACTION goes to the engine, then the lawyer checks the narration`() {
        val engine = FakeEngine("You climb down into the cellar.")

        val result = pipeline().play("I go down to the cellar", engine)

        assertThat(result).isEqualTo(
            PlayResult.Played(TurnOutcome.Completed("You climb down into the cellar.", 2), dungeonloop.workflow.lawyer.Verdict(emptyList()), corrected = false),
        )
        assertThat(engine.inputs).containsExactly("I go down to the cellar")
        assertThat(events.filterIsInstance<TraceEvent.LawyerChecked>().single().issues).isEmpty()
        // The lawyer sees the turn's state change.
        assertThat(llm.requests.single { it.caller.component == "lawyer" }.messages.toString()).contains("cellar")
    }

    @Test
    fun `a mismatch is sent back to the engine once, and the corrected narration is kept`() {
        verdict = """{"consistent":false,"issues":["Claims the player took the key, but nothing was taken."]}"""
        val engine = FakeEngine("You enter the cellar and pocket the key.")

        val result = pipeline().play("I go down to the cellar", engine) as PlayResult.Played

        assertThat(result.corrected).isTrue()
        assertThat(result.outcome).isEqualTo(TurnOutcome.Completed("You stand in the cellar, empty-handed.", 1))
        assertThat(engine.critiques.single()).startsWith("[Rules lawyer]").contains("nothing was taken")
        assertThat(calls("lawyer")).isEqualTo(1) // bounded: no second check
        assertThat(events.filterIsInstance<TraceEvent.LawyerChecked>().single().correcting).isTrue()
    }

    @Test
    fun `in audit mode the lawyer only records the mismatch`() {
        verdict = """{"consistent":false,"issues":["Claims the key was taken."]}"""
        val engine = FakeEngine("You pocket the key.")

        val result = pipeline(LawyerMode.AUDIT).play("I go down", engine) as PlayResult.Played

        assertThat(result.corrected).isFalse()
        assertThat(engine.critiques).isEmpty()
        assertThat(events.filterIsInstance<TraceEvent.LawyerChecked>().single().correcting).isFalse()
    }

    @Test
    fun `with the lawyer off and no router, the input goes straight to the engine`() {
        val engine = FakeEngine("You climb down.")

        val result = pipeline(LawyerMode.OFF, routing = false).play("I go down", engine)

        assertThat(result).isEqualTo(PlayResult.Played(TurnOutcome.Completed("You climb down.", 2), null, corrected = false))
        assertThat(llm.requests).isEmpty()
    }
}
