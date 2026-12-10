package dungeonloop.domain

/** New locations (with their exits), and the items / NPCs placed in them, to connect to [anchor]. */
data class AreaAddition(val anchor: LocationId, val locations: List<Location>, val items: List<Item>, val npcs: List<Npc>)

/**
 * Connects a new area (e.g. a side quest's) to the world at its anchor, an existing location. The anchor gets the
 * way back from each new location that has an exit to it, with the same locked value. Pure: a refused area changes
 * nothing, so this rule doubles as a dry run.
 *
 * The area must not make the world worse: the merged world may have no [validatePlayable] defect that the current
 * world does not already have. "No defect at all" would be wrong in play: a taken item is placed nowhere, a used
 * key opens no locked exit, and the validator, which starts a new game, reports both.
 */
fun GameState.addArea(area: AreaAddition): RuleResult<Change> {
    when {
        player.isDead -> return violated(RuleViolation.GameIsOver("the player is dead"))
        isQuestComplete -> return violated(RuleViolation.GameIsOver("the quest is complete"))
    }
    val errors = structureErrors(world, area)
    if (errors.isNotEmpty()) return violated(RuleViolation.AreaRejected(errors))

    val merged = world.merge(area)
    val known = validatePlayable(world).toSet()
    val added = validatePlayable(merged).filterNot { it in known }
    if (added.isNotEmpty()) return violated(RuleViolation.AreaRejected(added.map { it.message }))

    val event = GameEvent.AreaAdded(area.anchor, area.locations.map { it.id }, area.items.map { it.id }, area.npcs.map { it.id })
    return ok(Change(copy(world = merged), event))
}

/** What the validator cannot see on the merged world: where the area may connect, and what it may hold or unlock. */
private fun structureErrors(world: World, area: AreaAddition): List<String> {
    if (area.anchor !in world.locations) {
        return listOf("The anchor ${q(area.anchor)} is not a location of the world. Connect the area to an existing location.")
    }
    val newLocations = area.locations.map { it.id }
    return idErrors("location", newLocations.map { it.value }, world.locations.keys.map { it.value }.toSet()) +
        idErrors("item", area.items.map { it.id.value }, world.items.keys.map { it.value }.toSet()) +
        idErrors("NPC", area.npcs.map { it.id.value }, world.npcs.keys.map { it.value }.toSet()) +
        exitErrors(area, newLocations.toSet()) +
        placementErrors("item", "items", area.items.map { it.id.value }, area.locations.associate { it.id to it.items.map(ItemId::value) }) +
        placementErrors("NPC", "NPCs", area.npcs.map { it.id.value }, area.locations.associate { it.id to it.npcs.map(NpcId::value) }) +
        keyErrors(area, newLocations.toSet())
}

private fun idErrors(kind: String, ids: List<String>, existing: Set<String>): List<String> =
    ids.groupingBy { it }.eachCount().filterValues { it > 1 }
        .map { (id, count) -> "The new $kind id ${q(id)} is used $count times. Every id must be unique." } +
        ids.distinct().filter { it in existing }.map { "The $kind id ${q(it)} already exists in the world. Choose a new id." }

/** New exits lead to the anchor or to new locations only: an existing location could not get its way back. */
private fun exitErrors(area: AreaAddition, newLocations: Set<LocationId>): List<String> {
    val outside = area.locations.flatMap { location ->
        location.exits.map { it.to }.filter { it != area.anchor && it !in newLocations }.distinct().map { to ->
            "The new location ${q(location.id)} has an exit to ${q(to)}, which is neither the anchor ${q(area.anchor)} " +
                "nor a new location. The area joins the world only through its anchor."
        }
    }
    val connected = area.locations.any { it.exitTo(area.anchor) != null }
    return outside + listOfNotNull(
        ("No new location has an exit to the anchor ${q(area.anchor)}. " +
            "Give at least one of them an exit to it (its way back is added for you).").takeIf { !connected },
    )
}

/**
 * Each of the area's own items / NPCs is placed in exactly one new location, and a new location holds nothing else.
 * The validator alone would miss an item the player carries showing up in a new location too.
 */
private fun placementErrors(kind: String, plural: String, defined: List<String>, placed: Map<LocationId, List<String>>): List<String> {
    val own = defined.toSet()
    val foreign = placed.flatMap { (location, ids) ->
        ids.filter { it !in own }.map {
            "The new location ${q(location)} lists the $kind ${q(it)}, which is not one of the area's $plural. " +
                "A new location only holds the area's own $plural."
        }
    }
    val misplaced = own.mapNotNull { id ->
        val at = placed.filterValues { id in it }.keys.toList()
        when (at.size) {
            0 -> "The new $kind ${q(id)} is not placed in any new location. Place it in exactly one of: ${placed.keys.joinToString { q(it) }}."
            1 -> null
            else -> "The new $kind ${q(id)} is placed in several new locations (${at.joinToString { q(it) }}). Keep it in exactly one."
        }
    }
    return foreign + misplaced
}

/** A side area must not hand out a second key to the rest of the world (the main quest's lock, say). */
private fun keyErrors(area: AreaAddition, newLocations: Set<LocationId>): List<String> =
    area.items.mapNotNull { item ->
        val use = item.use as? ItemUse.UnlockExit ?: return@mapNotNull null
        if (use.from in newLocations || use.to in newLocations) return@mapNotNull null
        "The new item ${q(item.id)} unlocks ${show(use.from.value)}<->${show(use.to.value)}, an exit outside the new area. " +
            "A new item may only unlock an exit to or within the new area."
    }

/** Only called once [structureErrors] passed: ids are new and unique, the anchor exists. */
private fun World.merge(area: AreaAddition): World {
    val anchor = location(area.anchor)
    val waysBack = area.locations.mapNotNull { new -> new.exitTo(anchor.id)?.let { Exit(new.id, it.locked) } }
    return copy(
        locations = locations + (anchor.id to anchor.copy(exits = anchor.exits + waysBack)) + area.locations.associateBy { it.id },
        items = items + area.items.associateBy { it.id },
        npcs = npcs + area.npcs.associateBy { it.id },
    )
}

private const val SHOWN_MAX = 48

/** Ids come from an LLM: echo them with control characters neutralised and the length capped. */
private fun show(raw: String): String =
    raw.take(SHOWN_MAX).map { if (it.isISOControl()) '?' else it }.joinToString("") + if (raw.length > SHOWN_MAX) "..." else ""

private fun q(value: Any): String = "'${show(value.toString())}'"
