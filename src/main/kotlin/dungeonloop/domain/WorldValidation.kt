package dungeonloop.domain

import dungeonloop.domain.WorldDefect.Element

/*
 * The Adventure Forge's gate: plain-Kotlin checks of LLM-generated world content, run between workflow steps.
 * Each validator returns every defect it finds (an empty list means valid), sorted by message so the result
 * does not depend on map or set order. The input is untrusted: nothing here throws, and ids are neutralised
 * before being echoed in messages.
 */

/** Bounds a playable adventure must respect. Public so that generation prompts can quote them. */
object WorldLimits {
    /** Ids of locations, items and NPCs: snake_case, 1-40 characters (the same pattern as quest flag keys). */
    val ID = Regex("^[a-z][a-z0-9_]{0,39}$")
    val LOCATIONS = 4..10
    const val MAX_EXITS = 6
    val ITEMS = 1..12
    val NPCS = 0..6
    val FACTS_PER_NPC = 2..6
    val HEAL = 1..RuleViolation.MAX_HP_DELTA
    const val MAX_TITLE = 80
    const val MAX_INTRO = 1200
    const val MAX_GOAL = 300
    const val MAX_NAME = 60
    const val MAX_LOCATION_DESCRIPTION = 800
    const val MAX_ITEM_DESCRIPTION = 400
    const val MAX_PERSONA = 800
    const val MAX_FACT = 300
}

/** Something wrong with a generated world. The message is read by an LLM: it says what is wrong and how to fix it. */
sealed interface WorldDefect {
    val message: String

    enum class Element(private val label: String, val plural: String) {
        LOCATION("location", "locations"),
        ITEM("item", "items"),
        NPC("NPC", "NPCs");

        override fun toString() = label
    }

    data class MalformedId(val element: Element, val id: String) : WorldDefect {
        override val message get() =
            "The $element id ${q(id)} is malformed: ids are snake_case, 1-40 characters from a-z, 0-9 and _, " +
                "starting with a letter${suggestedId(id)?.let { " (e.g. ${q(it)})" } ?: ""}. Rename it everywhere it is used."
    }

    data class IdMismatch(val element: Element, val key: String, val id: String) : WorldDefect {
        override val message get() =
            "The $element listed under ${q(key)} has the id ${q(id)}. The key and the id must be identical: use the same id for both."
    }

    data class WrongCount(val element: Element, val count: Int, val allowed: IntRange) : WorldDefect {
        override val message get() =
            "There are $count ${element.plural}, but an adventure needs ${allowed.first} to ${allowed.last}. " +
                if (count < allowed.first) "Add at least ${allowed.first - count}." else "Remove at least ${count - allowed.last}."
    }

    data class UnknownStart(val start: LocationId, val known: List<LocationId>) : WorldDefect {
        override val message get() = "The start location ${q(start)} does not exist. Start in one of: ${list(known)}."
    }

    data class TooManyExits(val location: LocationId, val count: Int) : WorldDefect {
        override val message get() =
            "Location ${q(location)} has $count exits; the limit is ${WorldLimits.MAX_EXITS}. " +
                "Remove ${count - WorldLimits.MAX_EXITS} of them, together with their exits back."
    }

    data class ExitToItself(val location: LocationId) : WorldDefect {
        override val message get() = "Location ${q(location)} has an exit to itself. Remove it."
    }

    data class ExitToUnknown(val from: LocationId, val to: LocationId, val known: List<LocationId>) : WorldDefect {
        override val message get() =
            "Location ${q(from)} has an exit to ${q(to)}, which does not exist. Point it at one of ${list(known)}, or remove it."
    }

    data class DuplicateExit(val from: LocationId, val to: LocationId) : WorldDefect {
        override val message get() = "Location ${q(from)} lists its exit to ${q(to)} more than once. Keep a single one."
    }

    data class MissingReturnExit(val from: LocationId, val to: LocationId) : WorldDefect {
        override val message get() =
            "Location ${q(from)} has an exit to ${q(to)}, but ${q(to)} has no exit back to ${q(from)}. " +
                "Exits go both ways: add the exit back, with the same locked value."
    }

    data class LockMismatch(val lockedSide: LocationId, val openSide: LocationId) : WorldDefect {
        override val message get() =
            "The exit from ${q(lockedSide)} to ${q(openSide)} is locked, but the exit back from ${q(openSide)} is not. " +
                "A door is locked from both sides: set locked=true on both exits, or on neither."
    }

    data class Disconnected(val start: LocationId, val unreachable: List<LocationId>) : WorldDefect {
        override val message get() = if (unreachable.size == 1) {
            "Location ${list(unreachable)} is not connected to the start ${q(start)}, even with every door open. " +
                "Link it to the map with an exit and its exit back, or remove it."
        } else {
            "Locations ${list(unreachable)} are not connected to the start ${q(start)}, even with every door open. " +
                "Link each of them to the map with an exit and its exit back, or remove them."
        }
    }

    data class BlankText(val subject: String, val max: Int) : WorldDefect {
        override val message get() = "$subject is empty. Write 1 to $max characters."
    }

    data class TextTooLong(val subject: String, val length: Int, val max: Int) : WorldDefect {
        override val message get() = "$subject is $length characters long; the limit is $max. Shorten it."
    }

    data class ControlCharacter(val subject: String, val codePoint: Int, val lineBreaksAllowed: Boolean) : WorldDefect {
        override val message get() =
            "$subject contains the control character U+${codePoint.toString(16).uppercase().padStart(4, '0')}. Remove it: " +
                if (lineBreaksAllowed) "plain text only, line breaks (\\n) are allowed." else "plain text on a single line only."
    }

    data class NotPlaced(val element: Element, val id: String) : WorldDefect {
        override val message get() =
            "The $element ${q(id)} is not placed anywhere. Add it to the ${element.plural} of exactly one location."
    }

    data class PlacedMoreThanOnce(val element: Element, val id: String, val locations: List<LocationId>) : WorldDefect {
        override val message get() =
            "The $element ${q(id)} is placed in several locations (${list(locations)}). Keep it in exactly one."
    }

    data class UnknownPlaced(val element: Element, val id: String, val location: LocationId) : WorldDefect {
        override val message get() =
            "Location ${q(location)} lists the $element ${q(id)}, which is not defined. Define it, or remove it from ${q(location)}."
    }

    data class InvalidHeal(val item: ItemId, val amount: Int) : WorldDefect {
        override val message get() =
            "Item ${q(item)} heals $amount HP, but a heal amount must be between ${WorldLimits.HEAL.first} and " +
                "${WorldLimits.HEAL.last}. Use a small positive amount, such as 5."
    }

    data class InvalidFlag(val item: ItemId, val key: String, val reason: String) : WorldDefect {
        override val message get() =
            "Item ${q(item)} sets the quest flag ${q(key)}, which the rules refuse: $reason. Fix the flag's key or value."
    }

    data class KeyWithoutLockedExit(
        val item: ItemId,
        val from: LocationId,
        val to: LocationId,
        val exitExists: Boolean,
        val lockedExits: List<String>,
    ) : WorldDefect {
        override val message: String
            get() {
                val problem = if (exitExists) "that exit is not locked" else "there is no exit between ${q(from)} and ${q(to)}"
                val retarget = "point the item at a locked exit (${lockedExits.joinToString()})".takeIf { lockedExits.isNotEmpty() }
                val fixes = listOfNotNull(
                    "lock it on both sides".takeIf { exitExists },
                    retarget,
                    "remove the item's unlock effect".takeIf { retarget == null },
                )
                return "Item ${q(item)} unlocks the exit ${door(from, to)}, but $problem. " +
                    fixes.joinToString(", or ").replaceFirstChar { it.uppercase() } + "."
            }
    }

    data class LockedExitWithoutKey(val a: LocationId, val b: LocationId) : WorldDefect {
        override val message get() =
            "The locked exit ${door(a, b)} has no key: no item unlocks it. Add an item that unlocks it, placed where " +
                "the player can get it before reaching that exit, or make the exit unlocked."
    }

    data class UnknownGoalItem(val item: ItemId, val known: List<ItemId>) : WorldDefect {
        override val message get() = "The goal item ${q(item)} does not exist. Use one of the items (${list(known)}), or define it."
    }

    data class UnknownGoalLocation(val location: LocationId, val known: List<LocationId>) : WorldDefect {
        override val message get() = "The goal location ${q(location)} does not exist. Use one of the locations (${list(known)})."
    }

    data class GoalItemAtGoal(val item: ItemId, val location: LocationId) : WorldDefect {
        override val message get() =
            "The goal item ${q(item)} starts in the goal location ${q(location)}, so the quest is won as soon as it is " +
                "picked up. Place it in another location, ideally behind a locked exit."
    }

    /** The closure over the real rules never reaches a won state; [reason] says what blocks it and how to fix it. */
    data class Unsolvable(val reason: String) : WorldDefect {
        override val message get() = "The quest cannot be completed: $reason."
    }

    data class WrongFactCount(val npc: NpcId, val count: Int, val allowed: IntRange) : WorldDefect {
        override val message get() =
            "NPC ${q(npc)} has $count facts, but needs ${allowed.first} to ${allowed.last}. " +
                if (count < allowed.first) {
                    "Add short facts the player can learn by talking to them (hints about items, exits or the goal)."
                } else {
                    "Keep only the ${allowed.last} most useful ones."
                }
    }
}

/** Map stage: only locations exist yet. */
fun validateMap(start: LocationId, locations: Map<LocationId, Location>): List<WorldDefect> =
    mapDefects(start, locations).sortedBy { it.message }

/** Placement stage: everything except NPC personas/facts (not generated yet at that point). Includes [validateMap]. */
fun validateWorld(world: World): List<WorldDefect> =
    validateMap(world.start, world.locations) +
        contentDefects(world).sortedBy { it.message } +
        listOfNotNull(unsolvable(world))

/** NPC details, generated later: persona and facts. */
fun validateNpcDetails(world: World): List<WorldDefect> =
    world.npcs.flatMap { (id, npc) -> npcDetailDefects(id, npc) }.sortedBy { it.message }

/** Everything: what a playable adventure must satisfy (used before saving and when loading a file). */
fun validatePlayable(world: World): List<WorldDefect> = validateWorld(world) + validateNpcDetails(world)

// ---------------------------------------------------------------------------------------------------------
// Map

private fun mapDefects(start: LocationId, locations: Map<LocationId, Location>): List<WorldDefect> {
    val known = locations.keys.sortedBy { it.value }
    return listOfNotNull(
        WorldDefect.UnknownStart(start, known).takeIf { start !in locations },
        WorldDefect.WrongCount(Element.LOCATION, locations.size, WorldLimits.LOCATIONS)
            .takeIf { locations.size !in WorldLimits.LOCATIONS },
        disconnected(start, locations),
    ) + locations.flatMap { (id, location) ->
        identityDefects(Element.LOCATION, id.value, location.id.value) +
            exitDefects(start, id, location, locations, known) +
            text("Location ${q(id)} name", location.name, WorldLimits.MAX_NAME) +
            text("Location ${q(id)} description", location.description, WorldLimits.MAX_LOCATION_DESCRIPTION, lineBreaks = true)
    }
}

private fun exitDefects(
    start: LocationId,
    here: LocationId,
    location: Location,
    locations: Map<LocationId, Location>,
    known: List<LocationId>,
): List<WorldDefect> {
    val targets = location.exits.map { it.to }
    val tooMany = WorldDefect.TooManyExits(here, targets.size).takeIf { targets.size > WorldLimits.MAX_EXITS }
    return listOfNotNull(tooMany) + location.exits.distinctBy { it.to }.flatMap { exit ->
        val there = locations[exit.to]
        listOfNotNull(
            WorldDefect.DuplicateExit(here, exit.to).takeIf { targets.count { it == exit.to } > 1 },
            when {
                exit.to == here -> WorldDefect.ExitToItself(here)
                there == null -> WorldDefect.ExitToUnknown(here, exit.to, known)
                else -> wayBackDefect(start, here, exit, there)
            },
        )
    }
}

/**
 * Exits go both ways, locked or not on both sides. One exception keeps hand-made worlds like the sample's vault
 * valid: a door may stay open from inside a dead end that is not the start. The player can only get in there
 * through the locked side, and unlocking opens both sides, so that open way out is never used while locked.
 */
private fun wayBackDefect(start: LocationId, here: LocationId, exit: Exit, there: Location): WorldDefect? {
    val back = there.exitTo(here) ?: return WorldDefect.MissingReturnExit(from = here, to = exit.to)
    val opensFromInsideDeadEnd = exit.to != start && there.exits.all { it.to == here }
    return WorldDefect.LockMismatch(lockedSide = here, openSide = exit.to)
        .takeIf { exit.locked && !back.locked && !opensFromInsideDeadEnd }
}

/** Connected to the start when every door is open, following exits in either direction. */
private fun disconnected(start: LocationId, locations: Map<LocationId, Location>): WorldDefect? {
    if (start !in locations) return null
    val links = locations.flatMap { (here, location) ->
        location.exits.map { it.to }.filter { it in locations }.flatMap { listOf(here to it, it to here) }
    }.groupBy({ it.first }, { it.second })
    val unreachable = (locations.keys - reachable(start) { links[it].orEmpty() }).sortedBy { it.value }
    return WorldDefect.Disconnected(start, unreachable).takeIf { unreachable.isNotEmpty() }
}

// ---------------------------------------------------------------------------------------------------------
// Contents: texts, items, NPCs, placement, keys and goal

private fun contentDefects(world: World): List<WorldDefect> =
    text("The title", world.title, WorldLimits.MAX_TITLE) +
        text("The intro", world.intro, WorldLimits.MAX_INTRO, lineBreaks = true) +
        text("The goal description", world.goal.description, WorldLimits.MAX_GOAL) +
        countDefects(world) +
        world.items.flatMap { (id, item) -> itemDefects(world, id, item) } +
        world.npcs.flatMap { (id, npc) ->
            identityDefects(Element.NPC, id.value, npc.id.value) + text("NPC ${q(id)} name", npc.name, WorldLimits.MAX_NAME)
        } +
        placementDefects(
            Element.ITEM,
            defined = world.items.keys.map { it.value }.toSet(),
            placed = world.locations.mapValues { (_, location) -> location.items.map { it.value }.toSet() },
        ) +
        placementDefects(
            Element.NPC,
            defined = world.npcs.keys.map { it.value }.toSet(),
            placed = world.locations.mapValues { (_, location) -> location.npcs.map { it.value }.toSet() },
        ) +
        keylessDoors(world) +
        goalDefects(world)

private fun countDefects(world: World): List<WorldDefect> = listOfNotNull(
    WorldDefect.WrongCount(Element.ITEM, world.items.size, WorldLimits.ITEMS).takeIf { world.items.size !in WorldLimits.ITEMS },
    WorldDefect.WrongCount(Element.NPC, world.npcs.size, WorldLimits.NPCS).takeIf { world.npcs.size !in WorldLimits.NPCS },
)

private fun itemDefects(world: World, id: ItemId, item: Item): List<WorldDefect> =
    identityDefects(Element.ITEM, id.value, item.id.value) +
        text("Item ${q(id)} name", item.name, WorldLimits.MAX_NAME) +
        text("Item ${q(id)} description", item.description, WorldLimits.MAX_ITEM_DESCRIPTION, lineBreaks = true) +
        useDefects(world, id, item.use)

private fun useDefects(world: World, id: ItemId, use: ItemUse?): List<WorldDefect> = when (use) {
    null -> emptyList()
    is ItemUse.Heal -> listOfNotNull(WorldDefect.InvalidHeal(id, use.amount).takeIf { use.amount !in WorldLimits.HEAL })
    is ItemUse.SetFlag -> listOfNotNull(flagDefect(world, id, use), controlCharacter("Item ${q(id)} flag value", use.value, lineBreaks = false))
    is ItemUse.UnlockExit -> listOfNotNull(keyDefect(world.locations, id, use))
}

/** Asks the real rule, so the gate and the engine can never disagree about what a valid flag is. */
private fun flagDefect(world: World, id: ItemId, use: ItemUse.SetFlag): WorldDefect? =
    when (val result = GameState.start(world).setFlag(use.key, use.value)) {
        is RuleResult.Ok -> null
        is RuleResult.Violated -> WorldDefect.InvalidFlag(
            id, use.key, (result.violation as? RuleViolation.InvalidFlag)?.reason ?: result.violation.message,
        )
    }

/** A key must open a locked exit: the unlock rule opens both sides, so either side being locked will do. */
private fun keyDefect(locations: Map<LocationId, Location>, id: ItemId, use: ItemUse.UnlockExit): WorldDefect? {
    val ways = listOfNotNull(locations[use.from]?.exitTo(use.to), locations[use.to]?.exitTo(use.from))
    if (ways.any { it.locked }) return null
    return WorldDefect.KeyWithoutLockedExit(
        id, use.from, use.to, exitExists = ways.isNotEmpty(), lockedExits = lockedDoors(locations).map { it.toString() },
    )
}

private fun keylessDoors(world: World): List<WorldDefect> {
    val keyed = world.items.values.mapNotNull { it.unlocks() }.toSet()
    return lockedDoors(world.locations).filter { it !in keyed }.map { WorldDefect.LockedExitWithoutKey(it.a, it.b) }
}

private fun placementDefects(element: Element, defined: Set<String>, placed: Map<LocationId, Set<String>>): List<WorldDefect> =
    defined.mapNotNull { id ->
        val at = placed.filterValues { id in it }.keys.sortedBy { it.value }
        when (at.size) {
            0 -> WorldDefect.NotPlaced(element, id)
            1 -> null
            else -> WorldDefect.PlacedMoreThanOnce(element, id, at)
        }
    } + placed.flatMap { (location, ids) -> (ids - defined).map { WorldDefect.UnknownPlaced(element, it, location) } }

private fun goalDefects(world: World): List<WorldDefect> {
    val goal = world.goal
    val startsAtGoal = goal.item in world.items && world.locations[goal.location]?.items?.contains(goal.item) == true
    return listOfNotNull(
        WorldDefect.UnknownGoalItem(goal.item, world.items.keys.sortedBy { it.value }).takeIf { goal.item !in world.items },
        WorldDefect.UnknownGoalLocation(goal.location, world.locations.keys.sortedBy { it.value })
            .takeIf { goal.location !in world.locations },
        WorldDefect.GoalItemAtGoal(goal.item, goal.location).takeIf { startsAtGoal },
    )
}

// ---------------------------------------------------------------------------------------------------------
// NPC details

private fun npcDetailDefects(id: NpcId, npc: Npc): List<WorldDefect> =
    text("NPC ${q(id)} persona", npc.persona, WorldLimits.MAX_PERSONA, lineBreaks = true) +
        listOfNotNull(
            WorldDefect.WrongFactCount(id, npc.facts.size, WorldLimits.FACTS_PER_NPC)
                .takeIf { npc.facts.size !in WorldLimits.FACTS_PER_NPC },
        ) +
        npc.facts.flatMapIndexed { index, fact -> text("NPC ${q(id)} fact ${index + 1}", fact, WorldLimits.MAX_FACT) }

// ---------------------------------------------------------------------------------------------------------
// Solvability: a monotone closure over the real rules (move, take, use), never a re-implementation of them

/**
 * One step of the closure. [forward]: where the player can walk from the start. [home]: the part of it they can
 * also walk back from, so actions there can be done in any order; items are taken and keys used only there.
 * The final trip to the goal location may be one-way, hence [isSolved] looks at [forward].
 */
private data class Progress(val state: GameState, val forward: Set<LocationId>, val home: Set<LocationId>) {
    val world: World get() = state.world
    val isSolved: Boolean get() = world.goal.location in forward && state.at(world.goal.location).isQuestComplete
}

private fun unsolvable(world: World): WorldDefect? {
    if (!canSimulate(world)) return null
    val budget = world.locations.values.sumOf { it.items.size + it.exits.size } + 1
    val end = close(GameState.start(world), budget)
    return if (end.isSolved) null else WorldDefect.Unsolvable(explain(end))
}

/**
 * The rules look locations up and throw on broken references, so only simulate a world whose start, goal and
 * location keys are sound. Anything else is already reported by the structural checks.
 */
private fun canSimulate(world: World): Boolean =
    world.start in world.locations &&
        world.goal.location in world.locations &&
        world.goal.item in world.items &&
        world.locations.all { (key, location) -> key == location.id } &&
        world.locations.values.any { world.goal.item in it.items }

/**
 * Explores, takes every item and uses every key at home, until the quest is complete or nothing changes.
 * The inventory only grows and exits only unlock, so each productive round consumes an item or an exit:
 * [budget] is a guard against untrusted input, never reached in practice.
 */
private tailrec fun close(state: GameState, budget: Int): Progress {
    val progress = explore(state)
    if (progress.isSolved || budget <= 0) return progress
    val next = useKeys(takeItems(progress), progress.home)
    return if (next == state) progress else close(next, budget - 1)
}

private fun explore(state: GameState): Progress {
    val start = state.world.start
    val passages = state.world.locations.keys.associateWith { from ->
        state.world.location(from).exits.map { it.to }.filter { state.at(from).move(it) is RuleResult.Ok }
    }
    val back = passages.flatMap { (from, tos) -> tos.map { it to from } }.groupBy({ it.first }, { it.second })
    val forward = reachable(start) { passages[it].orEmpty() }
    val returning = reachable(start) { back[it].orEmpty() }
    return Progress(state, forward, forward intersect returning)
}

private fun takeItems(progress: Progress): GameState =
    progress.home.sortedBy { it.value }.fold(progress.state) { state, here ->
        state.world.location(here).items.sortedBy { it.value }.fold(state) { current, item ->
            current.at(here).take(item).stateOrNull()?.at(current.world.start) ?: current
        }
    }

/** Heal and SetFlag items are never used: they cannot open the way. */
private fun useKeys(state: GameState, home: Set<LocationId>): GameState =
    state.player.inventory.filter { state.world.isUsableKey(it) }.sortedBy { it.value }.fold(state) { current, key ->
        home.sortedBy { it.value }.fold(current) { now, here ->
            now.at(here).use(key, target = null).stateOrNull()?.at(now.world.start) ?: now
        }
    }

/** The unlock rule looks both ends up, so only keys between existing locations are tried. */
private fun World.isUsableKey(item: ItemId): Boolean {
    val use = items[item]?.use
    return use is ItemUse.UnlockExit && use.from in locations && use.to in locations
}

private fun explain(end: Progress): String {
    val goal = end.world.goal
    val held = goal.item in end.state.player.inventory
    val itemAt = whereIs(goal.item, end.world)
    if (!held && itemAt != null && itemAt in end.forward) {
        return "the goal item ${q(goal.item)} lies in ${q(itemAt)}, which the player can enter but not come back from " +
            "(an exit on the way back is missing or locked). Make every exit usable both ways, " +
            "or let the player unlock the way back from inside"
    }
    val target = if (held) {
        "the goal location ${q(goal.location)} cannot be reached with the goal item"
    } else {
        "the goal item ${q(goal.item)} (in ${itemAt?.let { q(it) } ?: "no location"}) cannot be reached"
    }
    val doors = blockingDoors(end)
    val stranded = (end.forward - end.home).sortedBy { it.value }
    return listOfNotNull(
        "$target, because ${describe(doors, end)}",
        "Also, the player can enter ${list(stranded)} but not come back (an exit on the way back is missing or locked)"
            .takeIf { stranded.isNotEmpty() },
        "Place each key where the player can reach it without crossing the exit it opens".takeIf { doors.isNotEmpty() },
    ).joinToString(". ")
}

/** Locked exits from where the player can walk to where they cannot: what stopped the closure. */
private fun blockingDoors(end: Progress): List<Door> =
    end.forward.flatMap { here ->
        end.world.location(here).exits
            .filter { it.locked && it.to in end.world.locations && it.to !in end.forward }
            .map { Door.between(here, it.to) }
    }.distinct().sortedBy { it.toString() }

private fun describe(doors: List<Door>, end: Progress): String = when (doors.size) {
    0 -> "no path leads there from the start, even through unlocked exits"
    1 -> "the locked exit ${doors.single()} has no key reachable before it (${keysOf(doors.single(), end)})"
    else -> "the locked exits ${doors.joinToString { "$it (${keysOf(it, end)})" }} have no key reachable before them"
}

private fun keysOf(door: Door, end: Progress): String {
    val keys = end.world.items.values.filter { it.unlocks() == door }.map { it.id }.sortedBy { it.value }
    if (keys.isEmpty()) return "no item unlocks it"
    return keys.joinToString { key ->
        val where = whereIs(key, end.world)?.let { "in ${q(it)}" }
            ?: if (key in end.state.player.inventory) "carried, but the player cannot get back to that exit" else "not placed anywhere"
        "key ${q(key)} is $where"
    }
}

private fun whereIs(item: ItemId, world: World): LocationId? =
    world.locations.values.filter { item in it.items }.map { it.id }.minByOrNull { it.value }

private fun GameState.at(location: LocationId): GameState = copy(player = player.copy(location = location))

private fun RuleResult<Change>.stateOrNull(): GameState? = (this as? RuleResult.Ok)?.value?.state

// ---------------------------------------------------------------------------------------------------------
// Small shared helpers

/** An exit pair seen as one door, named the same from either side. */
private data class Door(val a: LocationId, val b: LocationId) {
    override fun toString() = door(a, b)

    companion object {
        fun between(x: LocationId, y: LocationId) = if (x.value <= y.value) Door(x, y) else Door(y, x)
    }
}

private fun Item.unlocks(): Door? = (use as? ItemUse.UnlockExit)?.let { Door.between(it.from, it.to) }

private fun lockedDoors(locations: Map<LocationId, Location>): List<Door> =
    locations.flatMap { (here, location) ->
        location.exits.filter { it.locked && it.to != here && it.to in locations }.map { Door.between(here, it.to) }
    }.distinct().sortedBy { it.toString() }

private fun identityDefects(element: Element, key: String, id: String): List<WorldDefect> = listOfNotNull(
    WorldDefect.MalformedId(element, key).takeIf { !WorldLimits.ID.matches(key) },
    WorldDefect.IdMismatch(element, key, id).takeIf { key != id },
)

private fun text(subject: String, value: String, max: Int, lineBreaks: Boolean = false): List<WorldDefect> = listOfNotNull(
    WorldDefect.BlankText(subject, max).takeIf { value.isBlank() },
    WorldDefect.TextTooLong(subject, value.length, max).takeIf { value.length > max },
    controlCharacter(subject, value, lineBreaks),
)

/** Control characters (C0, DEL, C1: terminal escapes included) are refused; descriptions may keep line breaks. */
private fun controlCharacter(subject: String, value: String, lineBreaks: Boolean): WorldDefect? =
    value.firstOrNull { it.isISOControl() && !(lineBreaks && it == '\n') }
        ?.let { WorldDefect.ControlCharacter(subject, it.code, lineBreaks) }

private fun <T> reachable(from: T, next: (T) -> Iterable<T>): Set<T> {
    tailrec fun visit(frontier: List<T>, seen: Set<T>): Set<T> {
        if (frontier.isEmpty()) return seen
        val fresh = frontier.flatMap(next).filter { it !in seen }.distinct()
        return visit(fresh, seen + fresh)
    }
    return visit(listOf(from), setOf(from))
}

private const val SHOWN_MAX = 48
private val NOT_ID_CHARACTERS = Regex("[^a-z0-9]+")

/** Untrusted text echoed in a message: control characters neutralised, length capped. */
private fun show(raw: String): String =
    raw.take(SHOWN_MAX).map { if (it.isISOControl()) '?' else it }.joinToString("") + if (raw.length > SHOWN_MAX) "..." else ""

private fun q(value: Any): String = "'${show(value.toString())}'"

private fun list(values: List<Any>): String = if (values.isEmpty()) "none" else values.joinToString(limit = 12) { q(it) }

private fun door(a: LocationId, b: LocationId) = "${show(a.value)}<->${show(b.value)}"

private fun suggestedId(raw: String): String? =
    raw.lowercase().replace(NOT_ID_CHARACTERS, "_").trim('_').take(40).trimEnd('_')
        .takeIf { it != raw && WorldLimits.ID.matches(it) }
