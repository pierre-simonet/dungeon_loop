package dungeonloop.workflow.forge

import dungeonloop.agent.TokenBudget
import dungeonloop.i18n.Language
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.forge.ForgeFixtures.encode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AdventureForgeTest {

    private val events: MutableList<TraceEvent> = Collections.synchronizedList(mutableListOf())
    private val tracer = Tracer { events += it }
    private val settings = ForgeSettings(writerModel = "writer", criticModel = "critic", personaModel = "persona")

    /** Default answers for every step; a test overrides what it needs. */
    private open inner class Script {
        open fun premise(attempt: Int) = encode(ForgeFixtures.premise)
        open fun map(attempt: Int) = encode(ForgeFixtures.map)
        open fun placement(attempt: Int) = encode(ForgeFixtures.placement)
        open fun persona(npc: String, attempt: Int) = encode(ForgeFixtures.persona(npc))
        open fun critic(round: Int) = encode(ForgeFixtures.critic(8))
        open fun fixer(round: Int) = encode(ForgeFixtures.revised("Revised $round"))

        fun answer(request: LlmRequest): LlmResponse {
            val attempt = request.caller.iteration ?: 1
            val round = request.caller.detail?.removePrefix("round ")?.toIntOrNull() ?: 0
            val text = when (request.caller.component) {
                "forge.premise" -> premise(attempt)
                "forge.map" -> map(attempt)
                "forge.placement" -> placement(attempt)
                "forge.persona" -> persona(request.caller.detail!!, attempt)
                "forge.critic" -> critic(round)
                "forge.fixer" -> fixer(round)
                else -> error("unexpected caller ${request.caller}")
            }
            return Scripted.endTurn(text)
        }
    }

    private fun forge(script: Script, theme: String = "haunted lighthouse"): Pair<ForgeOutcome, RoutingLlmClient> {
        val llm = RoutingLlmClient(script::answer)
        return AdventureForge(llm, tracer, TokenBudget.UNLIMITED, settings).forge(theme, Language.EN) to llm
    }

    private fun RoutingLlmClient.calls(component: String) = requests.filter { it.caller.component == component }

    @Test
    fun `happy path - chain, gates, parallel personas and one critic round produce a playable world`() {
        val (outcome, llm) = forge(Script())

        outcome as ForgeOutcome.Forged
        assertThat(outcome.passed).isTrue()
        assertThat(outcome.rounds.map { it.round }).containsExactly(1)
        assertThat(outcome.doc).isEqualTo(ForgeFixtures.adventure.copy(language = "en")) // stamped with the language it was written in
        assertThat(outcome.world.title).isEqualTo("The Drowned Lamp")
        assertThat(llm.requests.map { it.caller.component }.distinct())
            .containsExactlyInAnyOrder("forge.premise", "forge.map", "forge.placement", "forge.persona", "forge.critic")
        // Every step asks for JSON with an explicit schema; each step uses the configured model.
        assertThat(llm.requests).allSatisfy { assertThat(it.outputSchema).isNotNull() }
        assertThat(llm.calls("forge.persona").map { it.model }.distinct()).containsExactly("persona")
        assertThat(llm.calls("forge.critic").map { it.model }).containsExactly("critic")
        assertThat(llm.calls("forge.map").map { it.model }).containsExactly("writer")
        // The trace tells the story.
        assertThat(events.first()).isEqualTo(TraceEvent.WorkflowStarted("forge", "haunted lighthouse"))
        assertThat(events.last()).isInstanceOf(TraceEvent.WorkflowEnded::class.java)
        assertThat(events.filterIsInstance<TraceEvent.CriticScored>().single().overall).isEqualTo(8.0)
    }

    @Test
    fun `each step's output feeds the next prompt (prompt chaining)`() {
        val (_, llm) = forge(Script())

        val mapPrompt = llm.calls("forge.map").single().messages.single().content.toString()
        val placementPrompt = llm.calls("forge.placement").single().messages.single().content.toString()
        assertThat(mapPrompt).contains("The Drowned Lamp")
        assertThat(placementPrompt).contains("The Drowned Lamp", "keeper_house")
    }

    @Test
    fun `a map that fails the gate is retried with the errors, then accepted`() {
        val script = object : Script() {
            override fun map(attempt: Int) = encode(if (attempt == 1) ForgeFixtures.asymmetricMap else ForgeFixtures.map)
        }

        val (outcome, llm) = forge(script)

        assertThat(outcome).isInstanceOf(ForgeOutcome.Forged::class.java)
        val maps = llm.calls("forge.map")
        assertThat(maps).hasSize(2)
        assertThat(maps[1].messages).hasSize(3) // prompt, the rejected answer, the errors
        assertThat(maps[1].messages[2].content.toString()).contains("keeper_house")
        val gates = events.filterIsInstance<TraceEvent.GateChecked>().filter { it.caller.component == "forge.map" }
        assertThat(gates.map { it.errors.isEmpty() }).containsExactly(false, true)
        assertThat(events.filterIsInstance<TraceEvent.StepFinished>().first { it.step == "map" }.outcome).isEqualTo("ok after 2 attempt(s)")
    }

    @Test
    fun `a map that keeps failing ends the workflow clearly`() {
        val script = object : Script() {
            override fun map(attempt: Int) = encode(ForgeFixtures.asymmetricMap)
        }

        val (outcome, llm) = forge(script)

        outcome as ForgeOutcome.Failed
        assertThat(outcome.step).isEqualTo("map")
        assertThat(outcome.errors).isNotEmpty()
        assertThat(llm.calls("forge.map")).hasSize(3) // 1 + 2 retries
        assertThat(llm.calls("forge.placement")).isEmpty()
    }

    @Test
    fun `personas run in parallel`() {
        val bothStarted = CountDownLatch(2)
        val script = object : Script() {
            override fun persona(npc: String, attempt: Int): String {
                bothStarted.countDown()
                // Sequential calls would wait here for a second call that never comes.
                check(bothStarted.await(5, TimeUnit.SECONDS)) { "the persona calls did not run concurrently" }
                return super.persona(npc, attempt)
            }
        }

        val (outcome, llm) = forge(script)

        assertThat(outcome).isInstanceOf(ForgeOutcome.Forged::class.java)
        assertThat(llm.calls("forge.persona").map { it.caller.detail }).containsExactlyInAnyOrder("keeper", "gull")
        assertThat(events.filterIsInstance<TraceEvent.StepFinished>().single { it.step == "personas" }.outcome).contains("2 in parallel")
    }

    @Test
    fun `a persona that keeps failing its gate fails the workflow`() {
        val script = object : Script() {
            override fun persona(npc: String, attempt: Int) =
                if (npc == "gull") encode(PersonaDoc("A gull.", emptyList())) else super.persona(npc, attempt)
        }

        val (outcome, llm) = forge(script)

        outcome as ForgeOutcome.Failed
        assertThat(outcome.step).isEqualTo("personas")
        assertThat(outcome.reason).contains("gull")
        assertThat(llm.calls("forge.critic")).isEmpty()
    }

    @Test
    fun `a low score sends the adventure to the fixer, then the critic accepts the revision`() {
        val script = object : Script() {
            override fun critic(round: Int) = encode(if (round == 1) ForgeFixtures.critic(5, "Hint the key.") else ForgeFixtures.critic(8))
        }

        val (outcome, llm) = forge(script)

        outcome as ForgeOutcome.Forged
        assertThat(outcome.passed).isTrue()
        assertThat(outcome.doc.title).isEqualTo("Revised 1")
        assertThat(outcome.rounds.map { it.critic.overall }).containsExactly(5.0, 8.0)
        assertThat(llm.calls("forge.fixer").single().messages.single().content.toString()).contains("Hint the key.")
    }

    @Test
    fun `the critic loop stops after the max fix rounds and keeps the best version`() {
        val script = object : Script() {
            override fun critic(round: Int) = encode(ForgeFixtures.critic(listOf(5, 6, 4)[round - 1], "Better."))
        }

        val (outcome, llm) = forge(script)

        outcome as ForgeOutcome.Forged
        assertThat(outcome.passed).isFalse()
        assertThat(llm.calls("forge.critic")).hasSize(3) // the first version + 2 fixed versions
        assertThat(llm.calls("forge.fixer")).hasSize(2)
        assertThat(outcome.doc.title).isEqualTo("Revised 1") // scored 6, the best
        assertThat(events.filterIsInstance<TraceEvent.CriticScored>().map { it.overall }).containsExactly(5.0, 6.0, 4.0)
    }

    @Test
    fun `a fixed version that breaks the rules is retried, like any gated step`() {
        val broken = ForgeFixtures.adventure.copy(title = "Broken", npcs = ForgeFixtures.adventure.npcs.map { it.copy(facts = emptyList()) })
        val script = object : Script() {
            override fun critic(round: Int) = encode(if (round == 1) ForgeFixtures.critic(5, "Fix it.") else ForgeFixtures.critic(9))
            override fun fixer(round: Int) = if (round == 1 && attempts++ == 0) encode(broken) else super.fixer(round)
            var attempts = 0
        }

        val (outcome, llm) = forge(script)

        outcome as ForgeOutcome.Forged
        assertThat(llm.calls("forge.fixer")).hasSize(2)
        assertThat(outcome.doc.title).isEqualTo("Revised 1")
    }

    @Test
    fun `an invalid theme fails before any call`() {
        val (outcome, llm) = forge(Script(), theme = " ")

        assertThat(outcome).isEqualTo(ForgeOutcome.Failed("input", "the theme must be 1 to 80 printable characters"))
        assertThat(llm.requests).isEmpty()
    }
}
