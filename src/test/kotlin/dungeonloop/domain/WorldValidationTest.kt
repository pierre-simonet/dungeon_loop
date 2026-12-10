package dungeonloop.domain

import dungeonloop.cli.SampleWorld
import dungeonloop.domain.WorldDefect.Element
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class WorldValidationTest {

    private val sample = SampleWorld.english

    @Test
    fun `the sample world is playable`() {
        assertThat(validatePlayable(sample)).isEmpty()
    }

    @Nested
    inner class TheMap {
        private fun validate(world: World) = validateMap(world.start, world.locations)

        @Test
        fun `an exit without its way back is reported`() {
            val world = sample.edit(PATH) { copy(exits = listOf(Exit(CHAPEL))) }

            assertThat(validate(world)).containsExactly(WorldDefect.MissingReturnExit(from = GREEN, to = PATH))
        }

        @Test
        fun `a door locked on one side only is reported`() {
            val world = sample.edit(PATH) { copy(exits = listOf(Exit(GREEN), Exit(CHAPEL, locked = true))) }

            val defects = validate(world)

            assertThat(defects).containsExactly(WorldDefect.LockMismatch(lockedSide = PATH, openSide = CHAPEL))
            assertThat(defects.single().message).contains("locked=true")
        }

        @Test
        fun `a dead-end room other than the start may keep its way out open, like the sample vault`() {
            assertThat(sample.location(CRYPT).exitTo(VAULT)?.locked).isTrue()
            assertThat(sample.location(VAULT).exitTo(CRYPT)?.locked).isFalse()

            assertThat(validate(sample)).isEmpty()
        }

        @Test
        fun `the open side must really be a dead end`() {
            val world = sample.withRoom("treasury", linkedTo = VAULT)

            assertThat(validate(world)).containsExactly(WorldDefect.LockMismatch(lockedSide = CRYPT, openSide = VAULT))
        }

        @Test
        fun `the open side must not be the start, even as a dead end`() {
            val cell = LocationId("cell")
            val corridor = LocationId("corridor")
            val locations = listOf(
                room("cell", Exit(corridor)),
                room("corridor", Exit(cell, locked = true), Exit(LocationId("hall"))),
                room("hall", Exit(corridor), Exit(LocationId("yard"))),
                room("yard", Exit(LocationId("hall"))),
            ).associateBy { it.id }

            assertThat(validateMap(cell, locations))
                .containsExactly(WorldDefect.LockMismatch(lockedSide = corridor, openSide = cell))
        }

        @Test
        fun `locations cut off from the start are reported, even when every door is open`() {
            val world = sample.withRoom("tower").withRoom("attic", linkedTo = LocationId("tower"))

            assertThat(validate(world))
                .containsExactly(WorldDefect.Disconnected(start = GREEN, unreachable = listOf(LocationId("attic"), LocationId("tower"))))
        }

        @Test
        fun `an exit to an unknown location is reported with the known ones`() {
            val world = sample.edit(CRYPT) { copy(exits = exits + Exit(LocationId("catacombs"))) }

            val defects = validate(world)

            assertThat(defects).containsExactly(
                WorldDefect.ExitToUnknown(from = CRYPT, to = LocationId("catacombs"), known = sample.locations.keys.sortedBy { it.value }),
            )
            assertThat(defects.single().message).contains("catacombs", "chapel_ruins")
        }

        @Test
        fun `an exit to itself and a duplicate exit are reported`() {
            val world = sample.edit(PATH) { copy(exits = exits + Exit(PATH) + Exit(GREEN)) }

            assertThat(validate(world)).containsExactlyInAnyOrder(
                WorldDefect.ExitToItself(PATH),
                WorldDefect.DuplicateExit(from = PATH, to = GREEN),
            )
        }

        @Test
        fun `more than six exits from one location is reported`() {
            val hub = LocationId("hub")
            val spokes = (1..7).map { room("spoke_$it", Exit(hub)) }
            val locations = (spokes + room("hub", *spokes.map { Exit(it.id) }.toTypedArray())).associateBy { it.id }

            assertThat(validateMap(hub, locations)).containsExactly(WorldDefect.TooManyExits(hub, count = 7))
        }

        @Test
        fun `a malformed id is reported with a suggestion`() {
            val world = sample.withRoom("Old Well", linkedTo = GREEN)

            val defects = validate(world)

            assertThat(defects).containsExactly(WorldDefect.MalformedId(Element.LOCATION, "Old Well"))
            assertThat(defects.single().message).contains("snake_case", "'old_well'")
        }

        @Test
        fun `a map key that differs from the location's own id is reported`() {
            val well = Location(LocationId("old_well"), "Old well", "A mossy well.", exits = listOf(Exit(GREEN)))
            val world = sample
                .copy(locations = sample.locations + (LocationId("well") to well))
                .edit(GREEN) { copy(exits = exits + Exit(LocationId("well"))) }

            assertThat(validate(world)).containsExactly(WorldDefect.IdMismatch(Element.LOCATION, key = "well", id = "old_well"))
        }

        @Test
        fun `an unknown start is reported`() {
            assertThat(validateMap(LocationId("nowhere"), sample.locations))
                .containsExactly(WorldDefect.UnknownStart(LocationId("nowhere"), sample.locations.keys.sortedBy { it.value }))
        }

        @Test
        fun `too few and too many locations are reported`() {
            assertThat(validateMap(LocationId("room_1"), chain(3)))
                .containsExactly(WorldDefect.WrongCount(Element.LOCATION, count = 3, allowed = 4..10))
            assertThat(validateMap(LocationId("room_1"), chain(11)))
                .containsExactly(WorldDefect.WrongCount(Element.LOCATION, count = 11, allowed = 4..10))
            assertThat(validateMap(LocationId("room_1"), chain(4))).isEmpty()
            assertThat(validateMap(LocationId("room_1"), chain(10))).isEmpty()
        }

        @Test
        fun `names and descriptions must be non-blank and short enough`() {
            val world = sample.edit(PATH) { copy(name = "x".repeat(61), description = "   ") }

            assertThat(validate(world)).containsExactlyInAnyOrder(
                WorldDefect.TextTooLong("Location 'forest_path' name", length = 61, max = 60),
                WorldDefect.BlankText("Location 'forest_path' description", max = 800),
            )
        }

        @Test
        fun `control characters are refused, but descriptions may contain line breaks`() {
            val world = sample.edit(PATH) { copy(name = "Old\tPath", description = "Line one.\nLine two, \u001B[31mred.") }

            val defects = validate(world)

            assertThat(defects).containsExactlyInAnyOrder(
                WorldDefect.ControlCharacter("Location 'forest_path' name", codePoint = 0x09, lineBreaksAllowed = false),
                WorldDefect.ControlCharacter("Location 'forest_path' description", codePoint = 0x1B, lineBreaksAllowed = true),
            )
            assertThat(defects.map { it.message }).anySatisfy { assertThat(it).contains("U+001B") }
        }
    }

    @Nested
    inner class Contents {
        @Test
        fun `an item placed nowhere is reported`() {
            val world = sample.withItem(Item(ItemId("rope"), "Rope", "A coil of rope."))

            assertThat(validateWorld(world)).containsExactly(WorldDefect.NotPlaced(Element.ITEM, "rope"))
        }

        @Test
        fun `an item placed twice is reported`() {
            val world = sample.edit(PATH) { copy(items = items + LANTERN) }

            assertThat(validateWorld(world))
                .containsExactly(WorldDefect.PlacedMoreThanOnce(Element.ITEM, "lantern", listOf(PATH, GREEN)))
        }

        @Test
        fun `a location listing an undefined item or NPC is reported`() {
            val world = sample.edit(PATH) { copy(items = items + ItemId("sword"), npcs = npcs + NpcId("ghost")) }

            assertThat(validateWorld(world)).containsExactlyInAnyOrder(
                WorldDefect.UnknownPlaced(Element.ITEM, "sword", PATH),
                WorldDefect.UnknownPlaced(Element.NPC, "ghost", PATH),
            )
        }

        @Test
        fun `an NPC placed nowhere is reported`() {
            val world = sample.edit(CHAPEL) { copy(npcs = emptySet()) }

            assertThat(validateWorld(world)).containsExactly(WorldDefect.NotPlaced(Element.NPC, "snikt"))
        }

        @Test
        fun `a heal amount outside 1 to MAX_HP_DELTA is reported`() {
            listOf(0, -3, RuleViolation.MAX_HP_DELTA + 1).forEach { amount ->
                val world = sample.editItem(HERBS) { copy(use = ItemUse.Heal(amount)) }

                assertThat(validateWorld(world)).containsExactly(WorldDefect.InvalidHeal(HERBS, amount))
            }
            assertThat(validateWorld(sample.editItem(HERBS) { copy(use = ItemUse.Heal(RuleViolation.MAX_HP_DELTA)) })).isEmpty()
        }

        @Test
        fun `a flag key the rules refuse is reported`() {
            val world = sample.editItem(LANTERN) { copy(use = ItemUse.SetFlag("Lantern Lit", "yes")) }

            val defect = validateWorld(world).single()

            assertThat(defect).isInstanceOf(WorldDefect.InvalidFlag::class.java)
            assertThat(defect.message).contains("'lantern'", "'Lantern Lit'", "snake_case")
        }

        @Test
        fun `a flag value the rules refuse is reported`() {
            val world = sample.editItem(LANTERN) { copy(use = ItemUse.SetFlag("lantern_lit", "y".repeat(101))) }

            assertThat(validateWorld(world).single().message).contains("1-100 characters")
            assertThat(validateWorld(sample.editItem(LANTERN) { copy(use = ItemUse.SetFlag("lantern_lit", "yes")) })).isEmpty()
        }

        @Test
        fun `a key for an exit that is not locked is reported`() {
            val world = sample.editItem(COIN) { copy(use = ItemUse.UnlockExit(from = GREEN, to = PATH)) }

            assertThat(validateWorld(world)).containsExactly(
                WorldDefect.KeyWithoutLockedExit(COIN, from = GREEN, to = PATH, exitExists = true, lockedExits = listOf("crypt<->vault")),
            )
        }

        @Test
        fun `a key for an exit that does not exist is reported`() {
            val world = sample.editItem(COIN) { copy(use = ItemUse.UnlockExit(from = GREEN, to = VAULT)) }

            val defects = validateWorld(world)

            assertThat(defects).containsExactly(
                WorldDefect.KeyWithoutLockedExit(COIN, from = GREEN, to = VAULT, exitExists = false, lockedExits = listOf("crypt<->vault")),
            )
            assertThat(defects.single().message).contains("no exit between", "crypt<->vault")
        }

        @Test
        fun `a locked exit without any key is reported, and blocks the quest`() {
            val world = sample
                .edit(CHAPEL) { copy(exits = listOf(Exit(PATH), Exit(CRYPT, locked = true))) }
                .edit(CRYPT) { copy(exits = listOf(Exit(CHAPEL, locked = true), Exit(VAULT, locked = true))) }

            val defects = validateWorld(world)

            assertThat(defects).hasSize(2)
            assertThat(defects.first()).isEqualTo(WorldDefect.LockedExitWithoutKey(CHAPEL, CRYPT))
            assertThat(defects.last()).isInstanceOf(WorldDefect.Unsolvable::class.java)
            assertThat(defects.last().message).contains("chapel_ruins<->crypt", "no item unlocks it")
        }

        @Test
        fun `too many items and NPCs are reported`() {
            val pebbles = (1..8).map { Item(ItemId("pebble_$it"), "Pebble", "A pebble.") }
            val goblins = (1..6).map { Npc(NpcId("goblin_$it"), "Goblin", "A goblin.", listOf("Grr.", "Hiss.")) }
            val crowded = pebbles.fold(sample) { world, pebble -> world.withItem(pebble, at = GREEN) }
            val mobbed = goblins.fold(sample) { world, goblin -> world.withNpc(goblin, at = CHAPEL) }

            assertThat(validateWorld(crowded)).containsExactly(WorldDefect.WrongCount(Element.ITEM, count = 13, allowed = 1..12))
            assertThat(validateWorld(mobbed)).containsExactly(WorldDefect.WrongCount(Element.NPC, count = 7, allowed = 0..6))
        }

        @Test
        fun `a malformed item id is reported`() {
            val world = sample.withItem(Item(ItemId("Rusty Nail"), "Rusty nail", "A bent nail."), at = GREEN)

            assertThat(validateWorld(world)).containsExactly(WorldDefect.MalformedId(Element.ITEM, "Rusty Nail"))
        }

        @Test
        fun `world texts are bounded and free of control characters`() {
            val world = sample
                .copy(title = "t".repeat(81), intro = "")
                .editItem(COIN) { copy(description = "Shiny\u0007") }
                .editNpc(SNIKT) { copy(name = "") }

            assertThat(validateWorld(world)).containsExactlyInAnyOrder(
                WorldDefect.TextTooLong("The title", length = 81, max = 80),
                WorldDefect.BlankText("The intro", max = 1200),
                WorldDefect.ControlCharacter("Item 'silver_coin' description", codePoint = 0x07, lineBreaksAllowed = true),
                WorldDefect.BlankText("NPC 'snikt' name", max = 60),
            )
        }
    }

    @Nested
    inner class Goal {
        @Test
        fun `the goal item must not start in the goal location`() {
            val world = sample.moveItem(MOONSTONE, from = VAULT, to = GREEN)

            assertThat(validateWorld(world)).containsExactly(WorldDefect.GoalItemAtGoal(MOONSTONE, GREEN))
        }

        @Test
        fun `a missing goal item is reported`() {
            val world = sample.copy(goal = sample.goal.copy(item = ItemId("grail")))

            assertThat(validateWorld(world))
                .containsExactly(WorldDefect.UnknownGoalItem(ItemId("grail"), sample.items.keys.sortedBy { it.value }))
        }

        @Test
        fun `a missing goal location is reported`() {
            val world = sample.copy(goal = sample.goal.copy(location = LocationId("castle")))

            assertThat(validateWorld(world))
                .containsExactly(WorldDefect.UnknownGoalLocation(LocationId("castle"), sample.locations.keys.sortedBy { it.value }))
        }
    }

    @Nested
    inner class Solvability {
        @Test
        fun `a key behind its own door makes the quest unsolvable`() {
            val world = sample.moveItem(KEY, from = CRYPT, to = VAULT)

            assertThat(validateWorld(world)).containsExactly(
                WorldDefect.Unsolvable(
                    "the goal item 'moonstone' (in 'vault') cannot be reached, because the locked exit crypt<->vault " +
                        "has no key reachable before it (key 'iron_key' is in 'vault'). " +
                        "Place each key where the player can reach it without crossing the exit it opens",
                ),
            )
        }

        @Test
        fun `the goal location may be out of reach even with the goal item in hand`() {
            val world = sample
                .copy(goal = QuestGoal("Bring the lantern to the vault.", item = LANTERN, location = VAULT))
                .moveItem(KEY, from = CRYPT, to = VAULT)

            val defect = validateWorld(world).single()

            assertThat(defect).isInstanceOf(WorldDefect.Unsolvable::class.java)
            assertThat(defect.message).contains("goal location 'vault' cannot be reached with the goal item", "crypt<->vault")
        }

        @Test
        fun `a one-way trap is not solvable, although every place can be visited`() {
            val defects = validateWorld(OneWay.world(bunkerKeyAt = OneWay.CELLAR))

            assertThat(defects).contains(WorldDefect.LockMismatch(lockedSide = OneWay.BUNKER, openSide = OneWay.SQUARE))
            assertThat(defects.last()).isInstanceOf(WorldDefect.Unsolvable::class.java)
            assertThat(defects.last().message).contains("'gem' lies in 'bunker'", "not come back")
        }

        @Test
        fun `a one-way door is solvable when its key can be fetched first`() {
            assertThat(validateWorld(OneWay.world(bunkerKeyAt = OneWay.FOUNTAIN)))
                .containsExactly(WorldDefect.LockMismatch(lockedSide = OneWay.BUNKER, openSide = OneWay.SQUARE))
        }
    }

    @Nested
    inner class NpcDetails {
        @Test
        fun `an NPC without facts is reported, but only at the NPC details stage`() {
            val world = sample.editNpc(SNIKT) { copy(persona = "", facts = emptyList()) }

            assertThat(validateWorld(world)).isEmpty()
            assertThat(validateNpcDetails(world)).containsExactlyInAnyOrder(
                WorldDefect.WrongFactCount(SNIKT, count = 0, allowed = 2..6),
                WorldDefect.BlankText("NPC 'snikt' persona", max = 800),
            )
        }

        @Test
        fun `an NPC with too many facts is reported`() {
            val world = sample.editNpc(SNIKT) { copy(facts = (1..7).map { "Fact $it." }) }

            assertThat(validateNpcDetails(world)).containsExactly(WorldDefect.WrongFactCount(SNIKT, count = 7, allowed = 2..6))
        }

        @Test
        fun `personas and facts are bounded and free of control characters`() {
            val world = sample.editNpc(SNIKT) { copy(persona = "p".repeat(801), facts = facts + "Snikt\u0000 hides a dagger.") }

            assertThat(validateNpcDetails(world)).containsExactlyInAnyOrder(
                WorldDefect.TextTooLong("NPC 'snikt' persona", length = 801, max = 800),
                WorldDefect.ControlCharacter("NPC 'snikt' fact 5", codePoint = 0x00, lineBreaksAllowed = false),
            )
        }
    }

    @Nested
    inner class Reporting {
        private val broken = sample
            .copy(title = " ")
            .with(room("garden", Exit(GREEN)))
            .withItem(Item(ItemId("rope"), "Rope", "A coil of rope."))
            .editItem(HERBS) { copy(use = ItemUse.Heal(0)) }
            .editNpc(SNIKT) { copy(facts = emptyList()) }

        @Test
        fun `several defects are reported together`() {
            val defects = validatePlayable(broken)

            assertThat(defects).containsExactlyInAnyOrder(
                WorldDefect.MissingReturnExit(from = LocationId("garden"), to = GREEN),
                WorldDefect.BlankText("The title", max = 80),
                WorldDefect.NotPlaced(Element.ITEM, "rope"),
                WorldDefect.InvalidHeal(HERBS, 0),
                WorldDefect.WrongFactCount(SNIKT, count = 0, allowed = 2..6),
            )
            assertThat(defects.first()).isInstanceOf(WorldDefect.MissingReturnExit::class.java)
            assertThat(defects.last()).isInstanceOf(WorldDefect.WrongFactCount::class.java)
        }

        @Test
        fun `the order does not depend on the order of maps, sets and exits`() {
            assertThat(validatePlayable(broken.reversedOrder())).isEqualTo(validatePlayable(broken))
        }

        @Test
        fun `garbage is reported, never thrown`() {
            val garbage = World(
                title = "", intro = "", start = LocationId("nowhere"),
                goal = QuestGoal("", ItemId("ghost_item"), LocationId("void")),
                locations = mapOf(
                    LocationId("A B") to Location(
                        LocationId("x"), "", "",
                        exits = listOf(Exit(LocationId("A B")), Exit(LocationId("zzz"), locked = true)),
                        items = setOf(ItemId("?")), npcs = setOf(NpcId("?")),
                    ),
                ),
                items = mapOf(ItemId("k") to Item(ItemId("k"), "", "", ItemUse.UnlockExit(LocationId("zzz"), LocationId("A B")))),
                npcs = mapOf(NpcId("n") to Npc(NpcId("n"), "", "", emptyList())),
            )
            val empty = garbage.copy(locations = emptyMap(), items = emptyMap(), npcs = emptyMap())
            val keyToNowhere = sample.editItem(KEY) { copy(use = ItemUse.UnlockExit(CRYPT, LocationId("zzz"))) }

            listOf(garbage, empty, keyToNowhere).forEach { world ->
                assertThatCode { validatePlayable(world) }.doesNotThrowAnyException()
                assertThat(validatePlayable(world)).isNotEmpty()
            }
            assertThat(validatePlayable(keyToNowhere).last()).isInstanceOf(WorldDefect.Unsolvable::class.java)
        }

        @Test
        fun `untrusted text is neutralised in messages`() {
            val world = sample.withRoom("evil\u001B[2J" + "x".repeat(200), linkedTo = GREEN)

            val defects = validateMap(world.start, world.locations)

            assertThat(defects).isNotEmpty()
            defects.forEach { assertThat(it.message).doesNotContain("\u001B").hasSizeLessThan(400) }
        }
    }
}

private val GREEN = LocationId("village_green")
private val PATH = LocationId("forest_path")
private val CHAPEL = LocationId("chapel_ruins")
private val CRYPT = LocationId("crypt")
private val VAULT = LocationId("vault")

private val LANTERN = ItemId("lantern")
private val COIN = ItemId("silver_coin")
private val HERBS = ItemId("healing_herbs")
private val KEY = ItemId("iron_key")
private val MOONSTONE = ItemId("moonstone")

private val SNIKT = NpcId("snikt")

/**
 *   fountain -- square --> bunker      (the bunker door is open going in, locked coming out)
 *                 |
 *              (locked) cellar
 *
 * The cellar key lies in the bunker and the bunker key in [bunkerKeyAt]. With the bunker key in the cellar,
 * the player can walk into the bunker and take the gem, but never come back: a closure that ignores one-way
 * passages would wrongly call this solvable.
 */
private object OneWay {
    val SQUARE = LocationId("square")
    val BUNKER = LocationId("bunker")
    val CELLAR = LocationId("cellar")
    val FOUNTAIN = LocationId("fountain")

    private val BUNKER_KEY = ItemId("bunker_key")
    private val CELLAR_KEY = ItemId("cellar_key")
    private val GEM = ItemId("gem")

    fun world(bunkerKeyAt: LocationId): World = World(
        title = "The One-Way Bunker",
        intro = "A quiet square, a bunker whose door locks behind you, and a sealed cellar.",
        start = SQUARE,
        goal = QuestGoal("Bring the gem back to the square.", item = GEM, location = SQUARE),
        locations = listOf(
            Location(SQUARE, "Square", "A quiet square.", listOf(Exit(BUNKER), Exit(CELLAR, locked = true), Exit(FOUNTAIN))),
            Location(BUNKER, "Bunker", "A concrete bunker.", listOf(Exit(SQUARE, locked = true)), items = setOf(CELLAR_KEY, GEM)),
            Location(CELLAR, "Cellar", "A sealed cellar.", listOf(Exit(SQUARE, locked = true))),
            Location(FOUNTAIN, "Fountain", "A dry fountain.", listOf(Exit(SQUARE))),
        ).associateBy { it.id },
        items = listOf(
            Item(BUNKER_KEY, "Bunker key", "Opens the bunker door.", use = ItemUse.UnlockExit(from = SQUARE, to = BUNKER)),
            Item(CELLAR_KEY, "Cellar key", "Opens the cellar door.", use = ItemUse.UnlockExit(from = SQUARE, to = CELLAR)),
            Item(GEM, "Gem", "A bright gem."),
        ).associateBy { it.id },
        npcs = emptyMap(),
    ).edit(bunkerKeyAt) { copy(items = items + BUNKER_KEY) }
}

private fun room(id: String, vararg exits: Exit) =
    Location(LocationId(id), "Room $id".take(60), "A plain room.", exits.toList())

/** A corridor of rooms room_1 -- room_2 -- ... -- room_count. */
private fun chain(count: Int): Map<LocationId, Location> = (1..count).map { i ->
    room("room_$i", *listOfNotNull(Exit(LocationId("room_${i - 1}")).takeIf { i > 1 }, Exit(LocationId("room_${i + 1}")).takeIf { i < count }).toTypedArray())
}.associateBy { it.id }

private fun World.with(location: Location): World = replace(location)

private fun World.edit(id: LocationId, change: Location.() -> Location): World = replace(location(id).change())

/** Adds a room, linked both ways to [linkedTo] if given. */
private fun World.withRoom(id: String, linkedTo: LocationId? = null): World {
    val added = with(room(id, *listOfNotNull(linkedTo?.let { Exit(it) }).toTypedArray()))
    return if (linkedTo == null) added else added.edit(linkedTo) { copy(exits = exits + Exit(LocationId(id))) }
}

private fun World.withItem(item: Item, at: LocationId? = null): World =
    copy(items = items + (item.id to item)).let { world -> at?.let { world.edit(it) { copy(items = items + item.id) } } ?: world }

private fun World.withNpc(npc: Npc, at: LocationId): World =
    copy(npcs = npcs + (npc.id to npc)).edit(at) { copy(npcs = npcs + npc.id) }

private fun World.editItem(id: ItemId, change: Item.() -> Item): World = copy(items = items + (id to items.getValue(id).change()))

private fun World.editNpc(id: NpcId, change: Npc.() -> Npc): World = copy(npcs = npcs + (id to npcs.getValue(id).change()))

private fun World.moveItem(item: ItemId, from: LocationId, to: LocationId): World =
    edit(from) { copy(items = items - item) }.edit(to) { copy(items = items + item) }

private fun World.reversedOrder(): World = copy(
    locations = locations.entries.reversed().associate { (id, location) ->
        id to location.copy(exits = location.exits.reversed(), items = location.items.reversed().toSet(), npcs = location.npcs.reversed().toSet())
    },
    items = items.entries.reversed().associate { it.toPair() },
    npcs = npcs.entries.reversed().associate { it.toPair() },
)
