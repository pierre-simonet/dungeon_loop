package dungeonloop.i18n

import dungeonloop.agent.TokenBudget
import dungeonloop.agent.TurnOutcome
import dungeonloop.agent.gm.GameEngine
import dungeonloop.agent.gm.GameMaster
import dungeonloop.agent.gm.GameMasterSettings
import dungeonloop.agent.gm.GameMasterTools
import dungeonloop.agent.gm.GameSession
import dungeonloop.agent.gm.gameMasterPrompt
import dungeonloop.cli.DungeonProperties
import dungeonloop.cli.GameFactory
import dungeonloop.cli.SampleWorld
import dungeonloop.domain.Dice
import dungeonloop.domain.GameState
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.Scripted
import dungeonloop.llm.ScriptedLlmClient
import dungeonloop.play.LawyerMode
import dungeonloop.play.TurnPipeline
import dungeonloop.trace.Tracer
import dungeonloop.workflow.engine.EnginePrompts
import dungeonloop.workflow.engine.WorkflowEngineSettings
import dungeonloop.workflow.engine.WorkflowGameMaster
import dungeonloop.workflow.forge.AdventureForge
import dungeonloop.workflow.forge.ForgeFixtures
import dungeonloop.workflow.forge.ForgePrompts
import dungeonloop.workflow.forge.ForgeSettings
import dungeonloop.workflow.lawyer.LawyerSettings
import dungeonloop.workflow.lawyer.RulesLawyer
import dungeonloop.workflow.routing.Router
import dungeonloop.workflow.routing.RouterPrompt
import dungeonloop.workflow.routing.RouterSettings
import dungeonloop.workflow.sidequest.SideQuestFixtures
import dungeonloop.workflow.sidequest.SideQuestForge
import dungeonloop.workflow.sidequest.SideQuestPrompts
import dungeonloop.workflow.sidequest.SideQuestSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The story language reaches every prompt that writes for the player, and only those. */
class PromptLanguageTest {

    private val tracer = Tracer { }
    private val rule = Language.FR.promptRule
    private val world = SampleWorld.english

    private fun session(language: Language, state: GameState = GameState.start(world)) =
        GameSession(state, Dice.seeded(1), language, tracer)

    // ---- the prompt texts ------------------------------------------------------------------------

    @Test
    fun `French prompts are the English prompts plus the rule, English prompts carry no rule`() {
        val prompts: Map<String, (Language) -> String> = mapOf(
            "gm" to { language -> gameMasterPrompt(world, sideQuests = true, language = language) },
            "narrator" to { language -> EnginePrompts.narrateSystem(world, language) },
            "router" to { language -> RouterPrompt.system(language) },
            "forge premise" to { language -> ForgePrompts.premiseSystem(language) },
            "forge designer" to { language -> ForgePrompts.designerSystem(language) },
            "forge persona" to { language -> ForgePrompts.personaSystem(language) },
            "side quest" to { language -> SideQuestPrompts.system(language) },
        )
        prompts.forEach { (name, prompt) ->
            val english = prompt(Language.EN)
            assertThat(english).describedAs(name).doesNotContain("Language:")
            assertThat(prompt(Language.FR)).describedAs(name).isEqualTo("$english\n\n$rule")
        }
    }

    @Test
    fun `the workflow's game-over line follows the story language`() {
        val state = GameState.start(world)
        assertThat(EnginePrompts.gameOver(state, Language.EN)).startsWith("The adventure is over")
        assertThat(EnginePrompts.gameOver(state, Language.FR)).startsWith("L'aventure est terminée")
    }

    // ---- the plumbing: the session's language reaches the requests ---------------------------------

    @Test
    fun `the agent Game Master of a French session sends the rule in its system prompt`() {
        val llm = ScriptedLlmClient(Scripted.endTurn("Vous regardez autour de vous."))
        val gm = GameMaster(session(Language.FR), llm, tracer, TokenBudget.UNLIMITED, GameMasterSettings("gm", 8, 1000, null, null))

        gm.play("Je regarde autour de moi")

        assertThat(llm.requests.single().system).endsWith(rule)
    }

    @Test
    fun `the workflow Game Master of a French session asks only the narrator for French`() {
        val llm = RoutingLlmClient { request ->
            when (request.caller.component) {
                "engine.classify" -> Scripted.json("""{"intent":"examine","target":"","needs_roll":false,"difficulty":0,"reason":"s"}""")
                "engine.resolve" -> Scripted.json("""{"actions":[],"summary":"s"}""")
                "engine.narrate" -> Scripted.endTurn("Vous observez le pré.")
                else -> error("unexpected ${request.caller}")
            }
        }
        val engine = WorkflowGameMaster(session(Language.FR), llm, tracer, TokenBudget.UNLIMITED, WorkflowEngineSettings("haiku", "sonnet"))

        engine.play("Je regarde autour de moi")

        assertThat(llm.system("engine.narrate")).endsWith(rule)
        assertThat(llm.system("engine.classify")).doesNotContain(rule)
        assertThat(llm.system("engine.resolve")).doesNotContain(rule)
    }

    @Test
    fun `the router answers in the story language of the engine's session`() {
        val llm = RoutingLlmClient { Scripted.json("""{"route":"META","reason":"inventory","reply":"Vous ne portez rien."}""") }
        val engine = object : GameEngine {
            override val name = "fake"
            override val session = session(Language.FR)
            override fun play(input: String): TurnOutcome = error("not reached")
            override fun correct(critique: String): TurnOutcome = error("not reached")
        }
        val pipeline = TurnPipeline(
            router = Router(llm, tracer, TokenBudget.UNLIMITED, RouterSettings(model = "cheap")),
            lawyer = RulesLawyer(llm, tracer, TokenBudget.UNLIMITED, LawyerSettings(model = "cheap")),
            tracer = tracer,
            lawyerMode = LawyerMode.OFF,
        )

        pipeline.play("Qu'est-ce que je porte ?", engine)

        assertThat(llm.system("router")).endsWith(rule)
    }

    @Test
    fun `a French forge writes in French, and its critic is not asked to`() {
        val llm = RoutingLlmClient(::forgeAnswer)

        val outcome = AdventureForge(llm, tracer, TokenBudget.UNLIMITED, ForgeSettings("writer", "critic", "persona")).forge("phare hanté", Language.FR)

        listOf("forge.premise", "forge.map", "forge.placement", "forge.persona").forEach {
            assertThat(llm.system(it)).describedAs(it).endsWith(rule)
        }
        assertThat(llm.system("forge.critic")).doesNotContain(rule)
        assertThat((outcome as dungeonloop.workflow.forge.ForgeOutcome.Forged).doc.language).isEqualTo("fr")
    }

    @Test
    fun `spawn_side_quest forges the area in the session's language`() {
        val llm = RoutingLlmClient(SideQuestFixtures.answer())
        val forge = SideQuestForge(llm, tracer, TokenBudget.UNLIMITED, SideQuestSettings(model = "quest-model"))
        val tools = GameMasterTools(session(Language.FR, SideQuestFixtures.state), forge, 2).registry()

        tools.execute(ContentBlock.ToolUse("toolu_q", "spawn_side_quest", buildJsonObject { put("hint", "un puits") }))

        assertThat(llm.requests.map { it.caller.component }).containsExactly("sidequest.idea", "sidequest.area")
        assertThat(llm.requests).allSatisfy { assertThat(it.system).endsWith(rule) }
    }

    @Test
    fun `a new game is played in the language it was started with`() {
        val factory = GameFactory(DungeonProperties())
        val game = factory.newGame(world, Language.FR, ScriptedLlmClient(), tracer, TokenBudget.UNLIMITED, Dice.seeded(1))

        assertThat(game.session.language).isEqualTo(Language.FR)
    }

    private fun RoutingLlmClient.system(component: String): String = requests.first { it.caller.component == component }.system

    private fun forgeAnswer(request: LlmRequest): LlmResponse = Scripted.endTurn(
        when (request.caller.component) {
            "forge.premise" -> ForgeFixtures.encode(ForgeFixtures.premise)
            "forge.map" -> ForgeFixtures.encode(ForgeFixtures.map)
            "forge.placement" -> ForgeFixtures.encode(ForgeFixtures.placement)
            "forge.persona" -> ForgeFixtures.encode(ForgeFixtures.persona(request.caller.detail!!))
            "forge.critic" -> ForgeFixtures.encode(ForgeFixtures.critic(8))
            else -> error("unexpected ${request.caller}")
        },
    )
}
