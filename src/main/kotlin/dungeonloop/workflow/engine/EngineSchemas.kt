package dungeonloop.workflow.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Explicit JSON schemas for the engine's structured steps (same API rules as ForgeSchemas: every
 * object has additionalProperties:false, no numeric or length bounds; those live in the gates).
 */
internal object EngineSchemas {

    private const val STR = """{"type":"string"}"""

    val classify: JsonObject = parse(
        """{"type":"object","additionalProperties":false,
            "required":["intent","target","needs_roll","difficulty","reason"],
            "properties":{
              "intent":{"type":"string","enum":["move","take","use","give","talk","fight","examine","other"]},
              "target":$STR,"needs_roll":{"type":"boolean"},"difficulty":{"type":"integer"},"reason":$STR}}""",
    )

    /** Only "type" is required: the fields an action needs depend on its type, and the gate checks them. */
    val resolve: JsonObject = parse(
        """{"type":"object","additionalProperties":false,"required":["actions","summary"],
            "properties":{
              "actions":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["type"],
                "properties":{
                  "type":{"type":"string","enum":["move","take","use","give","change_hp","set_flag"]},
                  "location_id":$STR,"item_id":$STR,"target":$STR,"npc_id":$STR,
                  "delta":{"type":"integer"},"reason":$STR,"key":$STR,"value":$STR}}},
              "summary":$STR}}""",
    )

    private fun parse(schema: String): JsonObject = Json.parseToJsonElement(schema).jsonObject
}
