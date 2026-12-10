package dungeonloop.agent.gm

import dungeonloop.agent.TokenBudget
import dungeonloop.agent.ToolRegistry
import dungeonloop.domain.Dice
import dungeonloop.domain.ItemId
import dungeonloop.domain.LocationId
import dungeonloop.domain.TestWorld
import dungeonloop.llm.ContentBlock
import dungeonloop.llm.LlmClient
import dungeonloop.llm.RoutingLlmClient
import dungeonloop.llm.StopReason
import dungeonloop.trace.TraceEvent
import dungeonloop.trace.Tracer
import dungeonloop.workflow.sidequest.SideQuestFixtures
import dungeonloop.workflow.sidequest.SideQuestForge
import dungeonloop.workflow.sidequest.SideQuestSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class GameMasterToolsTest {

    private val events = mutableListOf<TraceEvent>()
    private val session = GameSession(TestWorld.start(), Dice.seeded(3)) { events += it }
    private val tools = GameMasterTools(session).registry()

    private fun call(name: String, input: JsonObject = buildJsonObject {}): ContentBlock.ToolResult =
        tools.execute(ContentBlock.ToolUse("toolu_x", name, input))

    private fun ContentBlock.ToolResult.json() = Json.parseToJsonElement(content).jsonObject

    @Test
    fun `exposes the ten GM tools with explicit object schemas`() {
        assertThat(tools.specs.map { it.name }).containsExactly(
            "look_around", "get_player", "roll_dice", "move_player", "take_item",
            "use_item", "give_item", "change_hp", "talk_to_npc", "set_quest_flag",
        )
        tools.specs.forEach { spec ->
            assertThat(spec.inputSchema["type"]!!.jsonPrimitive.content).isEqualTo("object")
            val properties = spec.inputSchema["properties"]!!.jsonObject.keys
            val required = spec.inputSchema["required"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            assertThat(properties).describedAs(spec.name).containsAll(required)
        }
    }

    @Test
    fun `look_around describes exits, items and NPCs`() {
        val view = call("look_around").json()

        assertThat(view["location"]!!.jsonObject["id"]!!.jsonPrimitive.content).isEqualTo("hall")
        assertThat(view["exits"]!!.jsonArray.map { it.jsonObject["location_id"]!!.jsonPrimitive.content }).containsExactly("cellar")
        assertThat(view["items"]!!.jsonArray.map { it.jsonObject["item_id"]!!.jsonPrimitive.content }).containsExactly("potion", "rock")
    }

    @Test
    fun `a valid move changes the state, is traced and returns the new location`() {
        val result = call("move_player", buildJsonObject { put("location_id", "cellar") })

        assertThat(result.isError).isFalse()
        assertThat(session.state.player.location).isEqualTo(LocationId("cellar"))
        assertThat(result.json()["location"]!!.jsonObject["id"]!!.jsonPrimitive.content).isEqualTo("cellar")
        assertThat(result.json()["npcs"]!!.jsonArray).hasSize(1)
        assertThat(events).containsExactly(TraceEvent.StateChanged("moved", "hall -> cellar"))
    }

    @Test
    fun `a rule violation is an error result with hints, and nothing changes`() {
        val result = call("move_player", buildJsonObject { put("location_id", "vault") })

        assertThat(result.isError).isTrue()
        assertThat(result.content).contains("not adjacent", "Exits from 'hall': cellar")
        assertThat(session.state).isEqualTo(TestWorld.start())
        assertThat(events).isEmpty()
    }

    @Test
    fun `missing or mistyped arguments are error results`() {
        assertThat(call("move_player").content).isEqualTo("Missing required argument 'location_id'.")
        assertThat(call("move_player", buildJsonObject { put("location_id", 42) }).content).contains("must be a string")
        assertThat(call("change_hp", buildJsonObject { put("delta", "-3"); put("reason", "x") }).content).contains("must be an integer")
    }

    @Test
    fun `dice come from the seeded game dice, not from the model`() {
        val expected = Dice.seeded(3).roll("2d6+1")
        val result = call("roll_dice", buildJsonObject { put("notation", "2d6+1"); put("reason", "test") }).json()

        assertThat(result["total"]!!.jsonPrimitive.int).isEqualTo((expected as dungeonloop.domain.RuleResult.Ok).value.total)
        assertThat(call("roll_dice", buildJsonObject { put("notation", "99d6"); put("reason", "x") }).isError).isTrue()
    }

    @Test
    fun `talking requires the NPC to be here and returns persona and facts`() {
        val away = call("talk_to_npc", buildJsonObject { put("npc_id", "guard"); put("message", "hi") })
        assertThat(away.isError).isTrue()

        call("move_player", buildJsonObject { put("location_id", "cellar") })
        val here = call("talk_to_npc", buildJsonObject { put("npc_id", "guard"); put("message", "hi") }).json()

        assertThat(here["persona"]!!.jsonPrimitive.content).isEqualTo("Gruff and bored.")
        assertThat(here["facts"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("The key opens the vault.")
        assertThat(here["player_said"]!!.jsonPrimitive.content).isEqualTo("hi")
    }

    @Test
    fun `lethal damage reports the death`() {
        val result = call("change_hp", buildJsonObject { put("delta", -50); put("reason", "dragon") }).json()

        assertThat(result["hp"]!!.jsonPrimitive.int).isZero()
        assertThat(result["player_dead"]!!.jsonPrimitive.content).isEqualTo("true")
    }

    @Test
    fun `using an item reports its mechanical effect`() {
        call("take_item", buildJsonObject { put("item_id", "rock") })

        val result = call("use_item", buildJsonObject { put("item_id", "rock"); put("target", "window") }).json()

        assertThat(result["effect"]!!.jsonPrimitive.content).isEqualTo("no mechanical effect")
    }

    @Test
    fun `giving an item to an NPC here removes it from the inventory and is traced`() {
        call("take_item", buildJsonObject { put("item_id", "rock") })
        call("move_player", buildJsonObject { put("location_id", "cellar") })

        val result = call("give_item", buildJsonObject { put("item_id", "rock"); put("npc_id", "guard") })

        assertThat(result.isError).isFalse()
        val json = result.json()
        assertThat(json["ok"]!!.jsonPrimitive.content).isEqualTo("true")
        assertThat(json["given_to"]!!.jsonPrimitive.content).isEqualTo("guard")
        assertThat(json["inventory"]!!.jsonArray).isEmpty()
        assertThat(session.state.player.inventory).doesNotContain(ItemId("rock"))
        assertThat(events.last()).isEqualTo(TraceEvent.StateChanged("item_given", "rock -> guard"))
    }

    @Test
    fun `giving an item the player does not carry is an error result, and nothing changes`() {
        val result = call("give_item", buildJsonObject { put("item_id", "rock"); put("npc_id", "guard") })

        assertThat(result.isError).isTrue()
        assertThat(result.content).contains("does not carry 'rock'", "Inventory: empty")
        assertThat(session.state).isEqualTo(TestWorld.start())
        assertThat(events).isEmpty()
    }

    // ---- spawn_side_quest: the agent calls a workflow as a tool ------------------------------------

    private val questSession = GameSession(SideQuestFixtures.state, Dice.seeded(3)) { events += it }

    private fun questTools(llm: LlmClient, maxSideQuests: Int = 2): ToolRegistry {
        val forge = SideQuestForge(llm, Tracer {}, TokenBudget.UNLIMITED, SideQuestSettings(model = "quest-model"))
        return GameMasterTools(questSession, forge, maxSideQuests).registry()
    }

    private fun ToolRegistry.spawn(hint: String = "a reason to look around the village") =
        execute(ContentBlock.ToolUse("toolu_q", "spawn_side_quest", buildJsonObject { put("hint", hint) }))

    @Test
    fun `spawn_side_quest is absent without a forge`() {
        assertThat(tools.specs.map { it.name }).doesNotContain("spawn_side_quest")
    }

    @Test
    fun `the GM prompt mentions spawn_side_quest only when the GM has it`() {
        assertThat(gameMasterPrompt(TestWorld.world(), sideQuests = true)).contains("spawn_side_quest", "[Rules lawyer]")
        assertThat(gameMasterPrompt(TestWorld.world())).doesNotContain("spawn_side_quest")
    }

    @Test
    fun `with a forge, the GM has eleven tools, spawn_side_quest taking a required hint`() {
        val specs = questTools(RoutingLlmClient(SideQuestFixtures.answer())).specs

        assertThat(specs.map { it.name }).containsExactly(
            "look_around", "get_player", "roll_dice", "move_player", "take_item",
            "use_item", "give_item", "change_hp", "talk_to_npc", "set_quest_flag", "spawn_side_quest",
        )
        val spawn = specs.single { it.name == "spawn_side_quest" }
        assertThat(spawn.inputSchema["properties"]!!.jsonObject.keys).containsExactly("hint")
        assertThat(spawn.inputSchema["required"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("hint")
        assertThat(spawn.description).contains("expensive", "rarely", "never to replace the main quest")
    }

    @Test
    fun `spawn_side_quest forges an area, merges it into the live world and describes it`() {
        val result = questTools(RoutingLlmClient(SideQuestFixtures.answer())).spawn()

        assertThat(result.isError).isFalse()
        val json = result.json()
        assertThat(json["ok"]!!.jsonPrimitive.content).isEqualTo("true")
        assertThat(json["title"]!!.jsonPrimitive.content).isEqualTo("The Widow's Ring")
        assertThat(json["objective"]!!.jsonPrimitive.content).isEqualTo(SideQuestFixtures.idea.objective)
        assertThat(json["connected_to"]!!.jsonPrimitive.content).isEqualTo("village_green")
        assertThat(json["new_locations"]!!.jsonArray.map { it.jsonObject }).containsExactly(
            buildJsonObject { put("location_id", "old_well"); put("name", "Old Well") },
            buildJsonObject { put("location_id", "well_bottom"); put("name", "Bottom of the Well") },
        )
        assertThat(json["new_items"]!!.jsonArray.map { it.jsonObject["item_id"]!!.jsonPrimitive.content }).containsExactly("widow_ring", "bucket_rope")
        assertThat(json["new_npcs"]!!.jsonArray.single().jsonObject).isEqualTo(
            buildJsonObject { put("npc_id", "widow_mara"); put("name", "Mara the widow") },
        )

        val world = questSession.state.world
        assertThat(world.locations.keys).contains(LocationId("old_well"), LocationId("well_bottom"))
        assertThat(world.location(LocationId("village_green")).exitTo(LocationId("old_well"))).isNotNull()
        assertThat(events.last()).isEqualTo(
            TraceEvent.StateChanged("area_added", "old_well, well_bottom (from village_green), items widow_ring, bucket_rope, npcs widow_mara"),
        )
    }

    @Test
    fun `spawn_side_quest stops after the session limit, without calling the model`() {
        val llm = RoutingLlmClient(SideQuestFixtures.answer())
        val tools = questTools(llm, maxSideQuests = 1)
        assertThat(tools.spawn().isError).isFalse()
        val calls = llm.requests.size
        val state = questSession.state

        val refused = tools.spawn()

        assertThat(refused.isError).isTrue()
        assertThat(refused.content).isEqualTo("No more side quests in this session (max 1).")
        assertThat(llm.requests).hasSize(calls)
        assertThat(questSession.state).isEqualTo(state)
    }

    @Test
    fun `a forge failure is an error result, changes nothing and does not count against the limit`() {
        var broken = true
        val working = SideQuestFixtures.answer()
        val llm = RoutingLlmClient { request ->
            if (broken) working(request).copy(stopReason = StopReason.MaxTokens) else working(request)
        }
        val tools = questTools(llm, maxSideQuests = 1)

        val failed = tools.spawn()

        assertThat(failed.isError).isTrue()
        assertThat(failed.content).contains("No side quest was created", "max_tokens")
        assertThat(questSession.state).isEqualTo(SideQuestFixtures.state)

        broken = false
        assertThat(tools.spawn().isError).isFalse()
    }
}
