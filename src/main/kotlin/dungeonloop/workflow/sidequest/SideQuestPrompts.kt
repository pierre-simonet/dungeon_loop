package dungeonloop.workflow.sidequest

import dungeonloop.domain.GameState
import dungeonloop.i18n.Language
import dungeonloop.workflow.forge.ForgeSchemas
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The two steps' schemas, built from the Forge's fragments (same API rules: additionalProperties:false, no bounds). */
internal object SideQuestSchemas {
    private const val STR = ForgeSchemas.STR

    private val NPC = """{"type":"object","additionalProperties":false,
        "required":["id","name","location","persona","facts"],
        "properties":{"id":$STR,"name":$STR,"location":$STR,"persona":$STR,"facts":{"type":"array","items":$STR}}}"""

    val idea: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["title","hook","objective"],
            "properties":{"title":$STR,"hook":$STR,"objective":$STR}}""",
    )

    val area: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["locations","items","npcs"],
            "properties":{"locations":{"type":"array","items":${ForgeSchemas.LOCATION}},
              "items":{"type":"array","items":${ForgeSchemas.ITEM}},
              "npcs":{"type":"array","items":$NPC}}}""",
    )

    private fun parse(schema: String): JsonObject = Json.parseToJsonElement(schema).jsonObject
}

/**
 * The side quest's prompts. Like the Forge's, they state the rules the gates enforce; the gates stay the authority.
 * Built from the live state only (never `World.toDoc()`, which refuses a world where items have been taken).
 */
internal object SideQuestPrompts {

    fun system(language: Language = Language.EN) = language.appendTo(
        """
        |You design short, optional side quests for a text adventure run by a Game Master AI: a few minutes of play that
        |never replace or solve the main quest. Answer with JSON only, following the schema.
        """.trimMargin(),
    )

    fun idea(hint: String, state: GameState): String {
        val here = state.currentLocation
        return """
            |Adventure: "${state.world.title}"
            |Main quest: ${state.world.goal.description}
            |The player is in '${here.id}' (${here.name}): ${here.description}
            |The Game Master asks for: "$hint"
            |
            |Invent a short side quest that fits this adventure and starts where the player is. It must not involve the
            |main quest's items or places.
            |- title: at most 80 characters.
            |- hook: 1 or 2 sentences, at most 400 characters: how the player comes across it.
            |- objective: 1 sentence, at most 300 characters: what the player must do to complete it.
            """.trimMargin()
    }

    fun area(idea: String, state: GameState, limits: AreaLimits): String {
        val anchor = state.currentLocation
        val world = state.world
        val npcRule = if (limits.npcs.last >= 1) {
            "At most 1 NPC, placed in a new location, with a persona (2 to 4 sentences, at most 800 characters: voice, " +
                "manner, what they want) and 2 to 5 short facts (at most 300 characters each) that help with the objective."
        } else {
            "No NPC (the adventure holds as many as it can): leave \"npcs\" empty."
        }
        return """
            |Side quest (fixed):
            |$idea
            |
            |It happens in a small new area connected to the player's current location '${anchor.id}' (${anchor.name}): ${anchor.description}
            |
            |Ids already used in the adventure (never reuse one):
            |- locations: ${world.locations.keys.joinToString()}
            |- items: ${world.items.keys.joinToString()}
            |- NPCs: ${world.npcs.keys.joinToString().ifEmpty { "none" }}
            |
            |Design the area. Rules (a program checks every one of them, and rejects the answer otherwise):
            |- Ids are snake_case: lowercase letters, digits and underscores, starting with a letter, at most 40 characters.
            |- 1 to ${limits.locations.last} new locations. Their exits lead only to other new locations or to '${anchor.id}', and at
            |  least one new location has an exit to '${anchor.id}' (the game adds the way back). Between new locations, every
            |  exit exists in both directions. Leave every exit unlocked ("locked": false).
            |- 1 to ${limits.items.last} items, each placed in one of the new locations ("location" is its id). One of them is the
            |  reward for the objective. Optional use: {"kind":"heal","amount":1-10} (consumed when used) or
            |  {"kind":"set_flag","key":snake_case,"value":text}; never "unlock_exit". Items with no mechanical effect have no "use".
            |- $npcRule
            |- Names at most 60 characters. Descriptions: 1 to 3 sentences, second person, no exits listed.
            """.trimMargin()
    }
}
