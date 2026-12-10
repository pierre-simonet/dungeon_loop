package dungeonloop.adventure

import dungeonloop.adventure.ItemUseDoc.Kind
import dungeonloop.domain.Exit
import dungeonloop.domain.Item
import dungeonloop.domain.ItemId
import dungeonloop.domain.ItemUse
import dungeonloop.domain.Location
import dungeonloop.domain.LocationId
import dungeonloop.domain.Npc
import dungeonloop.domain.NpcId
import dungeonloop.domain.QuestGoal
import dungeonloop.domain.World

/** The outcome of mapping an [AdventureDoc] to a domain [World]. */
sealed interface DocMapping {
    data class Mapped(val world: World) : DocMapping

    /** Every structural problem found, worded for an LLM that must fix the JSON. Never empty. */
    data class Invalid(val errors: List<String>) : DocMapping
}

/**
 * Maps the document to a [World], or lists every structural problem that prevents it: duplicate ids,
 * items or NPCs placed in an unknown location, item uses missing fields (or carrying another kind's).
 * Never throws and never drops anything silently.
 *
 * It does not judge the adventure (connectivity, solvability, bounds, exit targets, start, goal...):
 * dangling ids are mapped through as they are, for the world validator to report.
 */
fun AdventureDoc.toWorld(): DocMapping {
    val errors = structuralErrors()
    if (errors.isNotEmpty()) return DocMapping.Invalid(errors)

    val itemsByLocation = items.groupBy({ it.location }, { ItemId(it.id) })
    val npcsByLocation = npcs.groupBy({ it.location }, { NpcId(it.id) })
    return DocMapping.Mapped(
        World(
            title = title,
            intro = intro,
            start = LocationId(start),
            goal = QuestGoal(goal.description, ItemId(goal.item), LocationId(goal.location)),
            locations = locations.associate { doc ->
                LocationId(doc.id) to Location(
                    id = LocationId(doc.id),
                    name = doc.name,
                    description = doc.description,
                    exits = doc.exits.map { Exit(LocationId(it.to), it.locked) },
                    items = itemsByLocation[doc.id].orEmpty().toSet(),
                    npcs = npcsByLocation[doc.id].orEmpty().toSet(),
                )
            },
            items = items.associate { doc -> ItemId(doc.id) to Item(ItemId(doc.id), doc.name, doc.description, doc.use?.toDomain()) },
            npcs = npcs.associate { doc -> NpcId(doc.id) to Npc(NpcId(doc.id), doc.name, doc.persona, doc.facts) },
        ),
    )
}

/**
 * The inverse of [toWorld]: `world.toDoc().toWorld()` gives back an equal world.
 *
 * @throws IllegalStateException if the world is inconsistent (an item or NPC placed in no location,
 *   in several, or placed but not defined; a map key that differs from its value's id): a programming error.
 */
fun World.toDoc(): AdventureDoc {
    checkKeys("location", locations) { it.id }
    checkKeys("item", items) { it.id }
    checkKeys("NPC", npcs) { it.id }
    val itemPlaces = placements("item", items.keys) { it.items }
    val npcPlaces = placements("NPC", npcs.keys) { it.npcs }
    return AdventureDoc(
        title = title,
        intro = intro,
        start = start.value,
        goal = GoalDoc(goal.description, goal.item.value, goal.location.value),
        locations = locations.values.map { location ->
            LocationDoc(location.id.value, location.name, location.description, location.exits.map { ExitDoc(it.to.value, it.locked) })
        },
        items = items.values.map { item ->
            ItemDoc(item.id.value, item.name, item.description, itemPlaces.getValue(item.id).value, item.use?.toDoc())
        },
        npcs = npcs.values.map { npc ->
            NpcDoc(npc.id.value, npc.name, npcPlaces.getValue(npc.id).value, npc.persona, npc.facts)
        },
    )
}

private fun AdventureDoc.structuralErrors(): List<String> = buildList {
    addAll(duplicates("location", locations.map { it.id }))
    addAll(duplicates("item", items.map { it.id }))
    addAll(duplicates("NPC", npcs.map { it.id }))

    val known = locations.map { it.id }.toSet()
    val knownList = if (known.isEmpty()) "(none)" else known.joinToString(", ")
    for (item in items) {
        if (item.location !in known) add("item '${item.id}' is placed in unknown location '${item.location}'; known locations: $knownList")
        item.use?.let { addAll(it.fieldErrors(item.id)) }
    }
    for (npc in npcs) {
        if (npc.location !in known) add("NPC '${npc.id}' is placed in unknown location '${npc.location}'; known locations: $knownList")
    }
}

private fun duplicates(kind: String, ids: List<String>): List<String> =
    ids.groupingBy { it }.eachCount()
        .filterValues { it > 1 }
        .map { (id, count) -> "duplicate $kind id '$id' (used $count times); every $kind id must be unique" }

/** The fields each use kind needs, in JSON order. */
private val Kind.fields: List<String>
    get() = when (this) {
        Kind.UNLOCK_EXIT -> listOf("from", "to")
        Kind.HEAL -> listOf("amount")
        Kind.SET_FLAG -> listOf("key", "value")
    }

/** The fields actually given (non-null), whatever the kind. An explicit JSON `null` counts as absent. */
private fun ItemUseDoc.presentFields(): List<String> = listOfNotNull(
    "from".takeIf { from != null },
    "to".takeIf { to != null },
    "amount".takeIf { amount != null },
    "key".takeIf { key != null },
    "value".takeIf { value != null },
)

private fun ItemUseDoc.fieldErrors(itemId: String): List<String> {
    val present = presentFields()
    val missing = kind.fields - present.toSet()
    val foreign = present - kind.fields.toSet()
    val needs = kind.fields.joinToString(" and ") { "'$it'" }
    return listOfNotNull(
        missing.takeIf { it.isNotEmpty() }?.let {
            "item '$itemId': use kind '${kind.jsonName}' is missing ${it.quoted()} (it needs $needs)"
        },
        foreign.takeIf { it.isNotEmpty() }?.let {
            "item '$itemId': use kind '${kind.jsonName}' does not take ${it.quoted()} (it only takes $needs); remove them"
        },
    )
}

private fun List<String>.quoted(): String = joinToString(", ") { "'$it'" }

/** Only called once [fieldErrors] found nothing, so every field the kind needs is present. */
private fun ItemUseDoc.toDomain(): ItemUse = when (kind) {
    Kind.UNLOCK_EXIT -> ItemUse.UnlockExit(LocationId(checked(from)), LocationId(checked(to)))
    Kind.HEAL -> ItemUse.Heal(checked(amount))
    Kind.SET_FLAG -> ItemUse.SetFlag(checked(key), checked(value))
}

private fun <T : Any> checked(field: T?): T = checkNotNull(field) { "use fields are validated before mapping" }

private fun ItemUse.toDoc(): ItemUseDoc = when (this) {
    is ItemUse.UnlockExit -> ItemUseDoc(Kind.UNLOCK_EXIT, from = from.value, to = to.value)
    is ItemUse.Heal -> ItemUseDoc(Kind.HEAL, amount = amount)
    is ItemUse.SetFlag -> ItemUseDoc(Kind.SET_FLAG, key = key, value = value)
}

private fun <K, V> checkKeys(kind: String, map: Map<K, V>, id: (V) -> K) {
    map.forEach { (key, value) -> check(key == id(value)) { "$kind key '$key' holds $kind '${id(value)}'" } }
}

/** Where each id is placed: exactly one location per id, and only ids the world defines. */
private fun <K> World.placements(kind: String, defined: Set<K>, held: (Location) -> Set<K>): Map<K, LocationId> {
    val places = locations.values
        .flatMap { location -> held(location).map { it to location.id } }
        .groupBy({ it.first }, { it.second })
    places.forEach { (id, where) ->
        check(id in defined) { "$kind '$id' is placed in ${where.joinToString(", ")} but is not defined in the world" }
        check(where.size == 1) { "$kind '$id' is placed in ${where.size} locations: ${where.joinToString(", ")}" }
    }
    defined.forEach { id -> check(id in places) { "$kind '$id' is not placed in any location" } }
    return places.mapValues { it.value.single() }
}
