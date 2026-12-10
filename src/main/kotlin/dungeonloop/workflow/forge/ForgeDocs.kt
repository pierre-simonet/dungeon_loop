package dungeonloop.workflow.forge

import dungeonloop.adventure.GoalDoc
import dungeonloop.adventure.ItemDoc
import dungeonloop.adventure.LocationDoc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * What each step of the Forge returns. Each shape has a JSON schema in ForgeSchemas: the API
 * guarantees the shape (structured outputs), the gates check everything the schema cannot.
 */

@Serializable
data class PremiseDoc(
    val title: String,
    val setting: String,
    val tone: String,
    val intro: String,
    val quest: String,
)

@Serializable
data class MapDoc(val start: String, val locations: List<LocationDoc>)

@Serializable
data class PlacementDoc(val goal: GoalDoc, val items: List<ItemDoc>, val npcs: List<PlacedNpcDoc>)

/** An NPC before its persona exists: [role] is a one-line brief for the persona step. */
@Serializable
data class PlacedNpcDoc(val id: String, val name: String, val location: String, val role: String)

@Serializable
data class PersonaDoc(val persona: String, val facts: List<String>)

@Serializable
data class CriticDoc(
    val coherence: Int,
    @SerialName("fun") val enjoyment: Int,
    val solvability: Int,
    val feedback: List<String>,
) {
    val scores: Map<String, Int> get() = mapOf("coherence" to coherence, "fun" to enjoyment, "solvability" to solvability)
    val overall: Double get() = (coherence + enjoyment + solvability) / 3.0
}

/** Parses model output. The schema guarantees the shape, so this is strict. */
internal val forgeJson = Json { ignoreUnknownKeys = false }

/** Compact JSON for prompts. */
internal val promptJson = Json { encodeDefaults = false }
