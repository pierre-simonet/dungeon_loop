package dungeonloop.domain

import dungeonloop.cli.SampleWorld
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class WorldExtensionTest {

    private val start = GameState.start(SampleWorld.english)

    private val green = LocationId("village_green")
    private val path = LocationId("forest_path")
    private val chapel = LocationId("chapel_ruins")
    private val crypt = LocationId("crypt")
    private val vault = LocationId("vault")
    private val glade = LocationId("hidden_glade")
    private val well = LocationId("old_well")
    private val ring = ItemId("silver_ring")
    private val hermit = NpcId("hermit")

    /** hidden_glade (hermit) <-> forest_path, and old_well (ring) behind the glade. */
    private val gladeLocation = Location(glade, "Hidden Glade", "A quiet glade.", exits = listOf(Exit(path), Exit(well)), npcs = setOf(hermit))
    private val wellLocation = Location(well, "Old Well", "A mossy well.", exits = listOf(Exit(glade)), items = setOf(ring))
    private val ringItem = Item(ring, "Silver ring", "A tarnished silver ring.")
    private val hermitNpc = Npc(hermit, "Old Hermit", "A wary hermit who talks to birds.", listOf("The ring fell into the well.", "Birds fear the well."))

    private fun area(
        anchor: LocationId = path,
        locations: List<Location> = listOf(gladeLocation, wellLocation),
        items: List<Item> = listOf(ringItem),
        npcs: List<Npc> = listOf(hermitNpc),
    ) = AreaAddition(anchor, locations, items, npcs)

    private fun RuleResult<Change>.rejection(): List<String> {
        val violation = violation()
        assertThat(violation).isInstanceOf(RuleViolation.AreaRejected::class.java)
        return (violation as RuleViolation.AreaRejected).errors
    }

    @Test
    fun `an area joins the world - new locations, the way back from the anchor, items and NPC placed, the event`() {
        val change = start.addArea(area()).ok()

        val world = change.state.world
        assertThat(world.locations.keys).containsExactly(green, path, chapel, crypt, vault, glade, well)
        assertThat(world.location(path).exits).containsExactly(Exit(green), Exit(chapel), Exit(glade))
        assertThat(world.location(glade)).isEqualTo(gladeLocation)
        assertThat(world.location(well).items).containsExactly(ring)
        assertThat(world.items[ring]).isEqualTo(ringItem)
        assertThat(world.npcs[hermit]).isEqualTo(hermitNpc)
        assertThat(change.event).isEqualTo(GameEvent.AreaAdded(path, listOf(glade, well), listOf(ring), listOf(hermit)))
        assertThat(change.state.player).isEqualTo(start.player)
        assertThat(validatePlayable(world)).isEmpty()
        // Immutable: the original state still holds the original world.
        assertThat(start.world).isEqualTo(SampleWorld.english)
    }

    @Test
    fun `the anchor's ways back keep each exit's locked value`() {
        val key = Item(ItemId("well_key"), "Well key", "A small bronze key.", use = ItemUse.UnlockExit(from = well, to = path))
        val gladeWithKey = gladeLocation.copy(items = setOf(key.id))
        val lockedWell = wellLocation.copy(exits = listOf(Exit(glade), Exit(path, locked = true)))

        val world = start.addArea(area(locations = listOf(gladeWithKey, lockedWell), items = listOf(ringItem, key))).ok().state.world

        assertThat(world.location(path).exits).containsExactly(Exit(green), Exit(chapel), Exit(glade), Exit(well, locked = true))
    }

    @Test
    fun `an id that already exists in the world is rejected`() {
        val lantern = ringItem.copy(id = ItemId("lantern"))
        val snikt = hermitNpc.copy(id = NpcId("snikt"))
        val crypt2 = wellLocation.copy(id = crypt, items = setOf(lantern.id))
        val glade2 = gladeLocation.copy(exits = listOf(Exit(path), Exit(crypt)), npcs = setOf(snikt.id))

        val errors = start.addArea(area(locations = listOf(glade2, crypt2), items = listOf(lantern), npcs = listOf(snikt))).rejection()

        assertThat(errors).contains(
            "The location id 'crypt' already exists in the world. Choose a new id.",
            "The item id 'lantern' already exists in the world. Choose a new id.",
            "The NPC id 'snikt' already exists in the world. Choose a new id.",
        )
    }

    @Test
    fun `an id used twice in the area is rejected`() {
        val errors = start.addArea(area(items = listOf(ringItem, ringItem.copy(name = "Another ring")))).rejection()

        assertThat(errors).contains("The new item id 'silver_ring' is used 2 times. Every id must be unique.")
    }

    @Test
    fun `an unknown anchor is rejected`() {
        val errors = start.addArea(area(anchor = LocationId("nowhere"))).rejection()

        assertThat(errors).containsExactly("The anchor 'nowhere' is not a location of the world. Connect the area to an existing location.")
    }

    @Test
    fun `an area without an exit to the anchor is rejected`() {
        val errors = start.addArea(area(locations = listOf(gladeLocation.copy(exits = listOf(Exit(well))), wellLocation))).rejection()

        assertThat(errors).containsExactly(
            "No new location has an exit to the anchor 'forest_path'. Give at least one of them an exit to it (its way back is added for you).",
        )
    }

    @Test
    fun `a new exit to an existing location other than the anchor is rejected`() {
        val errors = start.addArea(area(locations = listOf(gladeLocation.copy(exits = listOf(Exit(path), Exit(well), Exit(vault))), wellLocation)))
            .rejection()

        assertThat(errors).containsExactly(
            "The new location 'hidden_glade' has an exit to 'vault', which is neither the anchor 'forest_path' nor a new location. " +
                "The area joins the world only through its anchor.",
        )
    }

    @Test
    fun `an item that no new location holds is rejected - items go in the new locations, not in existing ones`() {
        val errors = start.addArea(area(locations = listOf(gladeLocation, wellLocation.copy(items = emptySet())))).rejection()

        assertThat(errors).containsExactly("The new item 'silver_ring' is not placed in any new location. Place it in exactly one of: 'hidden_glade', 'old_well'.")
    }

    @Test
    fun `a new location cannot hold an existing item, even one the player carries`() {
        val carrying = start.take(ItemId("lantern")).ok().state
        val withLantern = wellLocation.copy(items = setOf(ring, ItemId("lantern")))

        val errors = carrying.addArea(area(anchor = green, locations = listOf(gladeLocation.copy(exits = listOf(Exit(green), Exit(well))), withLantern)))
            .rejection()

        assertThat(errors).containsExactly(
            "The new location 'old_well' lists the item 'lantern', which is not one of the area's items. A new location only holds the area's own items.",
        )
    }

    @Test
    fun `a new item cannot unlock an exit outside the area - the main quest keeps its own key`() {
        val skeletonKey = ringItem.copy(use = ItemUse.UnlockExit(from = crypt, to = vault))

        val errors = start.addArea(area(items = listOf(skeletonKey))).rejection()

        assertThat(errors).containsExactly(
            "The new item 'silver_ring' unlocks crypt<->vault, an exit outside the new area. A new item may only unlock an exit to or within the new area.",
        )
    }

    @Test
    fun `a merge that breaks the world's bounds is rejected with the validator's message`() {
        val names = listOf("a1", "a2", "a3", "a4", "a5", "a6").map { LocationId(it) }
        val chain = names.mapIndexed { i, id ->
            val exits = listOfNotNull(if (i == 0) path else names[i - 1], names.getOrNull(i + 1)).map { Exit(it) }
            Location(id, "Room $id", "A bare room.", exits, items = if (i == 0) setOf(ring) else emptySet())
        }

        val errors = start.addArea(area(locations = chain, npcs = emptyList())).rejection()

        assertThat(errors).containsExactly(WorldDefect.WrongCount(WorldDefect.Element.LOCATION, 11, WorldLimits.LOCATIONS).message)
    }

    @Test
    fun `an invalid new element is reported by the world validator`() {
        val errors = start.addArea(area(npcs = listOf(hermitNpc.copy(facts = emptyList())))).rejection()

        assertThat(errors).containsExactly(WorldDefect.WrongFactCount(hermit, 0, WorldLimits.FACTS_PER_NPC).message)
    }

    @Test
    fun `a world in play keeps its own defects - only the ones the area would add count`() {
        // The player has taken the key (placed nowhere, the vault looks unreachable from the start)...
        val atCrypt = start.move(path).ok().state.move(chapel).ok().state.move(crypt).ok().state
        val keyTaken = atCrypt.take(ItemId("iron_key")).ok().state
        // ...then used it (the key now opens no locked exit).
        val keyUsed = keyTaken.use(ItemId("iron_key"), target = null).ok().state
        val atCryptArea = area(anchor = crypt, locations = listOf(gladeLocation.copy(exits = listOf(Exit(crypt), Exit(well))), wellLocation))

        for (state in listOf(keyTaken, keyUsed)) {
            assertThat(validatePlayable(state.world)).isNotEmpty()

            val change = state.addArea(atCryptArea).ok()

            assertThat(change.state.world.location(crypt).exits).contains(Exit(glade))
            assertThat(change.state.player).isEqualTo(state.player)
        }
    }

    @Test
    fun `no area once the game is over`() {
        val dead = start.copy(player = start.player.copy(hp = 0))

        assertThat(dead.addArea(area()).violation()).isEqualTo(RuleViolation.GameIsOver("the player is dead"))
    }

    @Test
    fun `the rejection message lists every error, for the model to fix`() {
        val message = RuleViolation.AreaRejected(listOf("First problem.", "Second problem.")).message

        assertThat(message).contains("- First problem.", "- Second problem.")
    }
}
