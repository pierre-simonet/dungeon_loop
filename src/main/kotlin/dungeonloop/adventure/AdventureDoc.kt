package dungeonloop.adventure

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The adventure file format (`adventures/<slug>.json`), also what the Forge asks the LLM to write.
 *
 * It mirrors the domain [dungeonloop.domain.World] with plain strings, so the domain stays free of
 * serialization concerns. Items and NPCs say where they are placed ([ItemDoc.location], [NpcDoc.location])
 * instead of locations listing them: that is easier for an LLM to produce consistently.
 * See `AdventureMapper.kt` for the conversion both ways.
 */
@Serializable
data class AdventureDoc(
    val title: String,
    val intro: String,
    /** Location id where the player starts. */
    val start: String,
    val goal: GoalDoc,
    val locations: List<LocationDoc>,
    val items: List<ItemDoc>,
    val npcs: List<NpcDoc>,
    /**
     * The language its texts are written in ("en", "fr"), stamped by the Forge. Null in files written before
     * languages existed: those are English. Not part of what the LLM writes.
     */
    val language: String? = null,
)

/** The quest is complete when the player holds [item] while standing in [location]. */
@Serializable
data class GoalDoc(val description: String, val item: String, val location: String)

@Serializable
data class LocationDoc(val id: String, val name: String, val description: String, val exits: List<ExitDoc>)

@Serializable
data class ExitDoc(val to: String, val locked: Boolean = false)

@Serializable
data class ItemDoc(
    val id: String,
    val name: String,
    val description: String,
    /** Id of the location the item lies in at the start. */
    val location: String,
    val use: ItemUseDoc? = null,
)

/** A flat union of the item effects: which fields are required depends on [kind]. */
@Serializable
data class ItemUseDoc(
    val kind: Kind,
    /** `unlock_exit`: one end of the locked exit. */
    val from: String? = null,
    /** `unlock_exit`: the other end of the locked exit. */
    val to: String? = null,
    /** `heal`: HP restored. */
    val amount: Int? = null,
    /** `set_flag`: the flag's key. */
    val key: String? = null,
    /** `set_flag`: the flag's value. */
    val value: String? = null,
) {
    @Serializable
    enum class Kind {
        @SerialName("unlock_exit") UNLOCK_EXIT,
        @SerialName("heal") HEAL,
        @SerialName("set_flag") SET_FLAG,
        ;

        /** The name written in JSON, e.g. `unlock_exit`: error messages for the LLM use it. */
        val jsonName: String get() = serializer().descriptor.getElementName(ordinal)
    }
}

@Serializable
data class NpcDoc(
    val id: String,
    val name: String,
    /** Id of the location the NPC stands in. */
    val location: String,
    val persona: String,
    val facts: List<String>,
)

/**
 * The one JSON codec for adventure documents: pretty-printed when written, strict when read
 * (unknown keys, missing fields, wrong types and trailing content are all errors).
 * Use it for files and for showing a document to the LLM in a prompt.
 */
object AdventureJson {
    val json: Json = Json { prettyPrint = true }

    fun encode(doc: AdventureDoc): String = json.encodeToString(AdventureDoc.serializer(), doc)

    /**
     * Parses [text] strictly. Note that the exception's message quotes the input: fine to show an LLM
     * that must fix its own JSON, not to echo file content back to a user.
     *
     * @throws SerializationException when [text] is not a valid adventure document.
     */
    fun decode(text: String): AdventureDoc = json.decodeFromString(AdventureDoc.serializer(), text)
}
