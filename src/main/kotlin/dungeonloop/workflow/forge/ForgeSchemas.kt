package dungeonloop.workflow.forge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Explicit JSON schemas for structured outputs (output_config.format). Rules of the API:
 * every object has additionalProperties:false, and there are no numeric or length bounds
 * (minimum, maxLength, ...): those are checked by the gates, in Kotlin.
 */
object ForgeSchemas {

    internal const val STR = """{"type":"string"}"""

    internal val LOCATION = """{"type":"object","additionalProperties":false,
        "required":["id","name","description","exits"],
        "properties":{"id":$STR,"name":$STR,"description":$STR,
          "exits":{"type":"array","items":{"type":"object","additionalProperties":false,
            "required":["to","locked"],"properties":{"to":$STR,"locked":{"type":"boolean"}}}}}}"""

    private val GOAL = """{"type":"object","additionalProperties":false,
        "required":["description","item","location"],
        "properties":{"description":$STR,"item":$STR,"location":$STR}}"""

    internal val ITEM = """{"type":"object","additionalProperties":false,
        "required":["id","name","description","location"],
        "properties":{"id":$STR,"name":$STR,"description":$STR,"location":$STR,
          "use":{"anyOf":[{"type":"null"},{"type":"object","additionalProperties":false,"required":["kind"],
            "properties":{"kind":{"type":"string","enum":["unlock_exit","heal","set_flag"]},
              "from":$STR,"to":$STR,"amount":{"type":"integer"},"key":$STR,"value":$STR}}]}}}"""

    val premise: JsonObject = parse(
        """{"type":"object","additionalProperties":false,
            "required":["title","setting","tone","intro","quest"],
            "properties":{"title":$STR,"setting":$STR,"tone":$STR,"intro":$STR,"quest":$STR}}""",
    )

    val map: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["start","locations"],
            "properties":{"start":$STR,"locations":{"type":"array","items":$LOCATION}}}""",
    )

    val placement: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["goal","items","npcs"],
            "properties":{"goal":$GOAL,"items":{"type":"array","items":$ITEM},
              "npcs":{"type":"array","items":{"type":"object","additionalProperties":false,
                "required":["id","name","location","role"],
                "properties":{"id":$STR,"name":$STR,"location":$STR,"role":$STR}}}}}""",
    )

    val persona: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["persona","facts"],
            "properties":{"persona":$STR,"facts":{"type":"array","items":$STR}}}""",
    )

    val critic: JsonObject = parse(
        """{"type":"object","additionalProperties":false,
            "required":["coherence","fun","solvability","feedback"],
            "properties":{"coherence":{"type":"integer"},"fun":{"type":"integer"},"solvability":{"type":"integer"},
              "feedback":{"type":"array","items":$STR}}}""",
    )

    /** The whole adventure, as saved in adventures/<slug>.json: what the fixer returns. */
    val adventure: JsonObject = parse(
        """{"type":"object","additionalProperties":false,
            "required":["title","intro","start","goal","locations","items","npcs"],
            "properties":{"title":$STR,"intro":$STR,"start":$STR,"goal":$GOAL,
              "locations":{"type":"array","items":$LOCATION},
              "items":{"type":"array","items":$ITEM},
              "npcs":{"type":"array","items":{"type":"object","additionalProperties":false,
                "required":["id","name","location","persona","facts"],
                "properties":{"id":$STR,"name":$STR,"location":$STR,"persona":$STR,
                  "facts":{"type":"array","items":$STR}}}}}}""",
    )

    private fun parse(schema: String): JsonObject = Json.parseToJsonElement(schema).jsonObject
}
