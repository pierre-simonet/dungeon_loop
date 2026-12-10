package dungeonloop.workflow.engine

import dungeonloop.domain.Action
import dungeonloop.domain.DiceRoll
import dungeonloop.domain.GameEvent
import dungeonloop.domain.ItemId
import dungeonloop.domain.LocationId
import dungeonloop.domain.NpcId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * What the engine's structured steps return, with their gates. The schemas (EngineSchemas) fix the
 * shape; the gates check the rest in plain Kotlin. Domain validity is NOT gated: the rules decide.
 */

@Serializable
enum class Intent {
    @SerialName("move") MOVE,
    @SerialName("take") TAKE,
    @SerialName("use") USE,
    @SerialName("give") GIVE,
    @SerialName("talk") TALK,
    @SerialName("fight") FIGHT,
    @SerialName("examine") EXAMINE,
    @SerialName("other") OTHER,
    ;

    val wire: String get() = name.lowercase()
}

/** The classifier's answer: what the player tries, and whether the dice decide it. */
@Serializable
data class ClassificationDoc(
    val intent: Intent,
    val target: String,
    @SerialName("needs_roll") val needsRoll: Boolean,
    val difficulty: Int,
    val reason: String,
)

@Serializable
enum class ActionType {
    @SerialName("move") MOVE,
    @SerialName("take") TAKE,
    @SerialName("use") USE,
    @SerialName("give") GIVE,
    @SerialName("change_hp") CHANGE_HP,
    @SerialName("set_flag") SET_FLAG,
    ;

    val wire: String get() = name.lowercase()
}

/** One proposed state change. Only the fields of its [type] matter; the others may be missing or empty. */
@Serializable
data class ActionDoc(
    val type: ActionType,
    @SerialName("location_id") val locationId: String? = null,
    @SerialName("item_id") val itemId: String? = null,
    val target: String? = null,
    @SerialName("npc_id") val npcId: String? = null,
    val delta: Int? = null,
    val reason: String? = null,
    val key: String? = null,
    val value: String? = null,
)

/** The resolver's answer: the state diff of the turn, as actions to apply in order. */
@Serializable
data class ResolutionDoc(val actions: List<ActionDoc>, val summary: String)

/** A 1d20 roll against the classifier's difficulty. */
data class RollCheck(val roll: DiceRoll, val difficulty: Int) {
    val success: Boolean get() = roll.total >= difficulty

    /** e.g. "1d20 = 14 vs DC 12: success". */
    fun describe(): String = "${roll.notation} = ${roll.total} vs DC $difficulty: ${if (success) "success" else "failure"}"
}

/** What became of one proposed action once the domain had its say. */
sealed interface ActionResult {
    val action: Action

    data class Applied(override val action: Action, val event: GameEvent) : ActionResult
    data class Rejected(override val action: Action, val reason: String) : ActionResult
}

/** Parses model output. The schema guarantees the shape, so this is strict. */
internal val engineJson = Json { ignoreUnknownKeys = false }

internal const val MIN_DIFFICULTY = 5
internal const val MAX_DIFFICULTY = 20
internal const val MAX_DELTA = 20

internal fun classificationErrors(doc: ClassificationDoc): List<String> =
    if (doc.needsRoll && doc.difficulty !in MIN_DIFFICULTY..MAX_DIFFICULTY) {
        listOf("'difficulty' must be from $MIN_DIFFICULTY to $MAX_DIFFICULTY when 'needs_roll' is true (it is ${doc.difficulty}).")
    } else {
        emptyList()
    }

/** Structural only: each action has the fields its type needs. Whether the rules accept it is the domain's call. */
internal fun resolutionErrors(doc: ResolutionDoc): List<String> =
    doc.actions.flatMapIndexed { index, action -> action.errors().map { "actions[$index] (${action.type.wire}): $it" } }

private fun ActionDoc.errors(): List<String> = buildList {
    fun required(field: String, value: String?) {
        if (value.isNullOrBlank()) add("'$field' is required.")
    }
    when (type) {
        ActionType.MOVE -> required("location_id", locationId)
        ActionType.TAKE, ActionType.USE -> required("item_id", itemId)
        ActionType.GIVE -> {
            required("item_id", itemId)
            required("npc_id", npcId)
        }
        ActionType.CHANGE_HP -> {
            val delta = delta
            if (delta == null) {
                add("'delta' is required.")
            } else if (delta !in -MAX_DELTA..MAX_DELTA) {
                add("'delta' must be an integer from -$MAX_DELTA to $MAX_DELTA (it is $delta).")
            }
            required("reason", reason)
        }
        ActionType.SET_FLAG -> {
            required("key", key)
            required("value", value)
        }
    }
}

/** The domain command for an action that passed [resolutionErrors] (its required fields are present). */
internal fun ActionDoc.toAction(): Action = when (type) {
    ActionType.MOVE -> Action.Move(LocationId(locationId.present("location_id")))
    ActionType.TAKE -> Action.Take(ItemId(itemId.present("item_id")))
    ActionType.USE -> Action.Use(ItemId(itemId.present("item_id")), target?.trim()?.ifEmpty { null })
    ActionType.GIVE -> Action.Give(ItemId(itemId.present("item_id")), NpcId(npcId.present("npc_id")))
    ActionType.CHANGE_HP -> Action.ChangeHp(checkNotNull(delta) { "ungated action: no 'delta'" }, reason.present("reason"))
    ActionType.SET_FLAG -> Action.SetFlag(key.present("key"), value.present("value"))
}

private fun String?.present(field: String): String =
    checkNotNull(this?.trim()?.ifEmpty { null }) { "ungated action: no '$field'" }
