package dungeonloop.agent.gm

import dungeonloop.agent.ToolArgs
import dungeonloop.agent.ToolDef
import dungeonloop.agent.ToolOutput
import dungeonloop.agent.ToolRegistry
import dungeonloop.domain.Change
import dungeonloop.domain.GameEvent
import dungeonloop.domain.GameState
import dungeonloop.domain.ItemId
import dungeonloop.domain.LocationId
import dungeonloop.domain.NpcId
import dungeonloop.domain.RuleResult
import dungeonloop.domain.addArea
import dungeonloop.workflow.sidequest.SideQuest
import dungeonloop.workflow.sidequest.SideQuestForge
import dungeonloop.workflow.sidequest.SideQuestOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The Game Master's tools. Each one validates its input, asks the domain to apply a rule and
 * returns JSON. The model never changes the state directly: a refused rule comes back as an error.
 * Schemas are written out by hand: this is exactly what the model sees.
 *
 * With [sideQuests], an 11th tool, spawn_side_quest, runs that workflow: at most [maxSideQuests]
 * successful spawns per session (per instance).
 */
class GameMasterTools(
    private val session: GameSession,
    private val sideQuests: SideQuestForge? = null,
    private val maxSideQuests: Int = 2,
) {
    private val state: GameState get() = session.state

    private var sideQuestsSpawned = 0

    fun registry() = ToolRegistry(
        listOf(
            ToolDef(
                "look_around",
                "Describe the player's current location: its exits (with whether they are locked), the visible items and the NPCs present. Read-only.",
                schema("""{"type":"object","properties":{}}"""),
            ) { ToolOutput.Ok(locationView().toString()) },

            ToolDef(
                "get_player",
                "Get the player's HP, max HP, location, inventory and the quest flags set so far. Read-only.",
                schema("""{"type":"object","properties":{}}"""),
            ) { ToolOutput.Ok(playerView().toString()) },

            ToolDef(
                "roll_dice",
                "Roll dice for anything uncertain (attacks, sneaking, persuading...). The game rolls, never you. " +
                    "Decide the difficulty BEFORE rolling, e.g. 1d20+2 against 12.",
                schema(
                    """{"type":"object","properties":{
                        "notation":{"type":"string","description":"Dice notation NdM+K, e.g. 1d20+2, 2d6, d8-1. Max 20 dice of 100 sides."},
                        "reason":{"type":"string","description":"What the roll decides, e.g. 'sneak past the goblin, DC 12'."}},
                       "required":["notation","reason"]}""",
                ),
            ) { args ->
                when (val roll = session.dice.roll(args.string("notation"))) {
                    is RuleResult.Violated -> ToolOutput.Error(roll.violation.message)
                    is RuleResult.Ok -> ToolOutput.Ok(
                        buildJsonObject {
                            put("notation", roll.value.notation)
                            putJsonArray("rolls") { roll.value.rolls.forEach { add(JsonPrimitive(it)) } }
                            put("modifier", roll.value.modifier)
                            put("total", roll.value.total)
                            put("reason", args.string("reason"))
                        }.toString(),
                    )
                }
            },

            ToolDef(
                "move_player",
                "Move the player to an adjacent, unlocked location. Returns the new location (no need to call look_around after).",
                schema(
                    """{"type":"object","properties":{
                        "location_id":{"type":"string","description":"Id of an adjacent location, as given in the exits of look_around."}},
                       "required":["location_id"]}""",
                ),
            ) { args -> change(state.move(LocationId(args.string("location_id")))) { locationView() } },

            ToolDef(
                "take_item",
                "Put an item that is in the player's current location into their inventory.",
                schema(
                    """{"type":"object","properties":{
                        "item_id":{"type":"string","description":"Id of an item visible in the current location."}},
                       "required":["item_id"]}""",
                ),
            ) { args -> change(state.take(ItemId(args.string("item_id")))) { playerView() } },

            ToolDef(
                "use_item",
                "Use an item from the inventory, optionally on a target. Returns the mechanical effect " +
                    "('no mechanical effect' means it is pure narration: describe it yourself). " +
                    "Handing an item to someone (bribe, trade, gift) is not a use: call give_item instead.",
                schema(
                    """{"type":"object","properties":{
                        "item_id":{"type":"string","description":"Id of an item in the player's inventory."},
                        "target":{"type":"string","description":"Optional free-text target, e.g. 'iron door' or 'goblin'."}},
                       "required":["item_id"]}""",
                ),
            ) { args ->
                change(state.use(ItemId(args.string("item_id")), args.optionalString("target"))) { event ->
                    JsonObject(mapOf("effect" to JsonPrimitive((event as GameEvent.ItemUsed).effect)) + playerView())
                }
            },

            ToolDef(
                "give_item",
                "Hand an item from the player's inventory to an NPC who is here (bribe, trade, gift). " +
                    "The item leaves the inventory. Use the exact ids from get_player / look_around.",
                schema(
                    """{"type":"object","properties":{
                        "item_id":{"type":"string","description":"Id of an item in the player's inventory."},
                        "npc_id":{"type":"string","description":"Id of an NPC present in the current location."}},
                       "required":["item_id","npc_id"]}""",
                ),
            ) { args ->
                change(state.give(ItemId(args.string("item_id")), NpcId(args.string("npc_id")))) { event ->
                    JsonObject(mapOf("given_to" to JsonPrimitive((event as GameEvent.ItemGiven).npc.value)) + playerView())
                }
            },

            ToolDef(
                "change_hp",
                "Damage (negative delta) or heal (positive delta) the player, e.g. after a failed roll. HP is clamped to [0, max]; at 0 the player dies.",
                schema(
                    """{"type":"object","properties":{
                        "delta":{"type":"integer","description":"HP change, non-zero, between -100 and 100."},
                        "reason":{"type":"string","description":"Why, e.g. 'goblin's club, failed dodge'."}},
                       "required":["delta","reason"]}""",
                ),
            ) { args -> change(state.changeHp(args.int("delta"), args.string("reason"))) { playerView() } },

            ToolDef(
                "talk_to_npc",
                "Talk to an NPC in the current location. Returns the NPC's persona and the facts they know; " +
                    "you then voice the NPC in character. They only reveal facts when it makes sense.",
                schema(
                    """{"type":"object","properties":{
                        "npc_id":{"type":"string","description":"Id of an NPC present in the current location."},
                        "message":{"type":"string","description":"What the player says to the NPC."}},
                       "required":["npc_id","message"]}""",
                ),
            ) { args ->
                when (val npc = state.npcHere(NpcId(args.string("npc_id")))) {
                    is RuleResult.Violated -> ToolOutput.Error(npc.violation.message)
                    is RuleResult.Ok -> ToolOutput.Ok(
                        buildJsonObject {
                            put("npc", npc.value.name)
                            put("persona", npc.value.persona)
                            putJsonArray("facts") { npc.value.facts.forEach { add(JsonPrimitive(it)) } }
                            put("player_said", args.string("message"))
                        }.toString(),
                    )
                }
            },

            ToolDef(
                "set_quest_flag",
                "Record a story fact that matters later, e.g. goblin_bribed=true or door_noticed=true.",
                schema(
                    """{"type":"object","properties":{
                        "key":{"type":"string","description":"snake_case key, e.g. goblin_bribed."},
                        "value":{"type":"string","description":"Value, e.g. 'true' or 'angry'."}},
                       "required":["key","value"]}""",
                ),
            ) { args -> change(state.setFlag(args.string("key"), args.string("value"))) { JsonObject(mapOf("flags" to flagsJson())) } },
        ) + listOfNotNull(sideQuests?.let(::spawnSideQuest)),
    )

    /** An agent calling a workflow as a tool: the forge proposes an area, the domain merges it. */
    private fun spawnSideQuest(forge: SideQuestForge) = ToolDef(
        "spawn_side_quest",
        "Create a short optional side quest: a small new area (1 to 3 locations, with items and maybe an NPC) connected to " +
            "the player's current location. Use it when the player looks for something new to do or explores beyond the known " +
            "world. It is expensive (several LLM calls): use it rarely, at most once per player request, and never to replace " +
            "the main quest. Returns the quest and the new ids: describe the new area only from this result.",
        schema(
            """{"type":"object","properties":{
                "hint":{"type":"string","description":"What the player is looking for, in a few words, e.g. 'something to do in the village'."}},
               "required":["hint"]}""",
        ),
    ) { args ->
        if (sideQuestsSpawned >= maxSideQuests) {
            ToolOutput.Error("No more side quests in this session (max $maxSideQuests).")
        } else {
            when (val outcome = forge.forge(args.string("hint"), state, session.language)) {
                is SideQuestOutcome.Failed -> ToolOutput.Error(
                    "No side quest was created (nothing changed): ${outcome.reason}." +
                        outcome.errors.joinToString("") { "\n- $it" },
                )
                is SideQuestOutcome.Ready -> when (val applied = session.apply(state.addArea(outcome.quest.area))) {
                    is RuleResult.Violated -> ToolOutput.Error(applied.violation.message)
                    is RuleResult.Ok -> {
                        sideQuestsSpawned++
                        ToolOutput.Ok(sideQuestView(outcome.quest).toString())
                    }
                }
            }
        }
    }

    private fun sideQuestView(quest: SideQuest): JsonObject = buildJsonObject {
        put("ok", true)
        put("title", quest.title)
        put("objective", quest.objective)
        put("connected_to", quest.area.anchor.value)
        putJsonArray("new_locations") {
            quest.area.locations.forEach { addJsonObject { put("location_id", it.id.value); put("name", it.name) } }
        }
        putJsonArray("new_items") {
            quest.area.items.forEach { addJsonObject { put("item_id", it.id.value); put("name", it.name) } }
        }
        putJsonArray("new_npcs") {
            quest.area.npcs.forEach { addJsonObject { put("npc_id", it.id.value); put("name", it.name) } }
        }
    }

    /** Applies a rule through the session: on success, "ok" + the given view; on failure, the violation. */
    private fun change(result: RuleResult<Change>, view: (GameEvent) -> JsonObject): ToolOutput =
        when (val applied = session.apply(result)) {
            is RuleResult.Violated -> ToolOutput.Error(applied.violation.message)
            is RuleResult.Ok -> ToolOutput.Ok(JsonObject(mapOf("ok" to JsonPrimitive(true)) + view(applied.value.event) + endings()).toString())
        }

    private fun endings(): Map<String, JsonElement> = buildMap {
        if (state.isQuestComplete) put("quest_complete", JsonPrimitive(true))
        if (state.player.isDead) put("player_dead", JsonPrimitive(true))
    }

    private fun locationView(): JsonObject = buildJsonObject {
        val world = state.world
        val here = state.currentLocation
        putJsonObject("location") {
            put("id", here.id.value)
            put("name", here.name)
            put("description", here.description)
        }
        putJsonArray("exits") {
            here.exits.forEach { exit ->
                addJsonObject {
                    put("location_id", exit.to.value)
                    put("name", world.location(exit.to).name)
                    put("locked", exit.locked)
                }
            }
        }
        putJsonArray("items") {
            here.items.forEach { id ->
                val item = world.items.getValue(id)
                addJsonObject { put("item_id", id.value); put("name", item.name); put("description", item.description) }
            }
        }
        putJsonArray("npcs") {
            here.npcs.forEach { id -> addJsonObject { put("npc_id", id.value); put("name", world.npcs.getValue(id).name) } }
        }
    }

    private fun playerView(): JsonObject = buildJsonObject {
        val player = state.player
        put("hp", player.hp)
        put("max_hp", player.maxHp)
        put("location_id", player.location.value)
        putJsonArray("inventory") {
            player.inventory.forEach { id ->
                val item = state.world.items.getValue(id)
                addJsonObject { put("item_id", id.value); put("name", item.name); put("description", item.description) }
            }
        }
        put("flags", flagsJson())
    }

    private fun flagsJson(): JsonObject = buildJsonObject { state.flags.forEach { (k, v) -> put(k, v) } }

    private fun schema(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
}
