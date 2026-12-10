package dungeonloop.workflow.sidequest

import dungeonloop.agent.TokenBudget
import dungeonloop.domain.GameState
import dungeonloop.domain.ItemId
import dungeonloop.domain.LocationId
import dungeonloop.domain.NpcId
import dungeonloop.domain.RuleResult
import dungeonloop.domain.addArea
import dungeonloop.llm.LlmException
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.sidequest.SideQuestFixtures.encode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SideQuestForgeTest {

    private val events = mutableListOf<TraceEvent>()
    private val tracer = Tracer { events += it }
    private val settings = SideQuestSettings(model = "quest-model")
    private val hint = "something to do in the village"

    private fun forge(
        route: (LlmRequest) -> LlmResponse = SideQuestFixtures.answer(),
        state: GameState = SideQuestFixtures.state,
    ): Pair<SideQuestOutcome, RoutingLlmClient> {
        val llm = RoutingLlmClient(route)
        return SideQuestForge(llm, tracer, TokenBudget.UNLIMITED, settings).forge(hint, state) to llm
    }

    private fun RoutingLlmClient.calls(component: String) = requests.filter { it.caller.component == component }

    @Test
    fun `happy path - the idea feeds the area, both gated, and the quest's area fits the world`() {
        val (outcome, llm) = forge()

        outcome as SideQuestOutcome.Ready
        val quest = outcome.quest
        assertThat(quest.title).isEqualTo("The Widow's Ring")
        assertThat(quest.objective).isEqualTo(SideQuestFixtures.idea.objective)
        assertThat(quest.area.anchor).isEqualTo(LocationId("village_green"))
        assertThat(quest.area.locations.map { it.id.value }).containsExactly("old_well", "well_bottom")
        assertThat(quest.area.locations.first { it.id.value == "well_bottom" }.items).containsExactly(ItemId("widow_ring"))
        assertThat(quest.area.items.map { it.id.value }).containsExactly("widow_ring", "bucket_rope")
        assertThat(quest.area.npcs.map { it.id }).containsExactly(NpcId("widow_mara"))
        assertThat(SideQuestFixtures.state.addArea(quest.area)).isInstanceOf(RuleResult.Ok::class.java)

        assertThat(llm.requests.map { it.caller.component }).containsExactly("sidequest.idea", "sidequest.area")
        assertThat(llm.requests).allSatisfy {
            assertThat(it.outputSchema).isNotNull()
            assertThat(it.model).isEqualTo("quest-model")
        }
        val ideaPrompt = llm.calls("sidequest.idea").single().messages.single().content.toString()
        assertThat(ideaPrompt).contains("The Moonstone of Brackenford", "Bring the Moonstone back", "Brackenford Green", hint)
        val areaPrompt = llm.calls("sidequest.area").single().messages.single().content.toString()
        assertThat(areaPrompt).contains("The Widow's Ring", "village_green", "iron_key", "snikt", "chapel_ruins")

        assertThat(events.last()).isInstanceOf(TraceEvent.WorkflowEnded::class.java)
        assertThat(events.filterIsInstance<TraceEvent.StepFinished>().map { it.workflow to it.step to it.outcome }).containsExactly(
            "sidequest" to "idea" to "ok after 1 attempt(s)",
            "sidequest" to "area" to "ok after 1 attempt(s)",
        )
    }

    @Test
    fun `it is a nested workflow - the Game Master's turn keeps its totals`() {
        forge()

        assertThat(events.first()).isEqualTo(TraceEvent.WorkflowStarted("sidequest", hint, nested = true))
    }

    @Test
    fun `an area the dry run rejects is retried with the domain's errors, then accepted`() {
        val (outcome, llm) = forge(SideQuestFixtures.answer(area = { attempt -> encode(if (attempt == 1) SideQuestFixtures.clashing else SideQuestFixtures.area) }))

        assertThat(outcome).isInstanceOf(SideQuestOutcome.Ready::class.java)
        val areas = llm.calls("sidequest.area")
        assertThat(areas).hasSize(2)
        assertThat(areas[1].messages).hasSize(3) // the prompt, the rejected answer, the errors
        assertThat(areas[1].messages[2].content.toString()).contains("The item id 'lantern' already exists in the world")
        val gates = events.filterIsInstance<TraceEvent.GateChecked>().filter { it.caller.component == "sidequest.area" }
        assertThat(gates.map { it.errors.isEmpty() }).containsExactly(false, true)
    }

    @Test
    fun `an area that keeps failing its gate fails the side quest after the max retries`() {
        val (outcome, llm) = forge(SideQuestFixtures.answer(area = { encode(SideQuestFixtures.duplicated) }))

        outcome as SideQuestOutcome.Failed
        assertThat(outcome.reason).contains("area")
        assertThat(outcome.errors).anySatisfy { assertThat(it).contains("duplicate item id 'widow_ring'") }
        assertThat(llm.calls("sidequest.area")).hasSize(3) // 1 + 2 retries
        assertThat((events.last() as TraceEvent.WorkflowEnded).outcome).startsWith("FAILED")
    }

    @Test
    fun `an idea that breaks the gate is retried`() {
        val tooLong = SideQuestFixtures.idea.copy(title = "x".repeat(81))

        val (outcome, llm) = forge(SideQuestFixtures.answer(idea = { attempt -> encode(if (attempt == 1) tooLong else SideQuestFixtures.idea) }))

        assertThat(outcome).isInstanceOf(SideQuestOutcome.Ready::class.java)
        assertThat(llm.calls("sidequest.idea")[1].messages[2].content.toString()).contains("'title' must be 1 to 80 characters")
    }

    @Test
    fun `an API error fails the side quest without throwing`() {
        val (outcome, _) = forge(route = { throw LlmException("overloaded") })

        outcome as SideQuestOutcome.Failed
        assertThat(outcome.reason).contains("idea", "LLM call failed: overloaded")
    }

    @Test
    fun `no LLM call once the game is over`() {
        val over = SideQuestFixtures.state.let { it.copy(player = it.player.copy(hp = 0)) }

        val (outcome, llm) = forge(state = over)

        assertThat(outcome).isEqualTo(SideQuestOutcome.Failed("the game is over"))
        assertThat(llm.requests).isEmpty()
    }
}
