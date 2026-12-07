package dungeonloop.cli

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

/**
 * The hardcoded Phase 1 adventure (Phase 2 will generate worlds instead).
 *
 *   village_green -- forest_path -- chapel_ruins -- crypt ==(locked: iron_key)== vault
 *
 * The goblin guarding the crypt stairs is a *narrative* obstacle (only the GM's judgement enforces it),
 * while the vault door is a *mechanical* one (the domain refuses the move until it is unlocked).
 */
object SampleWorld {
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

    val world = World(
        title = "The Moonstone of Brackenford",
        intro = "The village of Brackenford has gone dark since the Moonstone was stolen from its shrine. " +
            "Rumour says it was hidden in the vault beneath the ruined chapel, past the old forest. " +
            "You stand on the village green at dusk, ready to bring it home.",
        start = GREEN,
        goal = QuestGoal("Bring the Moonstone back to Brackenford's village green.", item = MOONSTONE, location = GREEN),
        locations = listOf(
            Location(
                GREEN, "Brackenford Green",
                "A small village green around an empty shrine. Worried villagers watch from their doorways. A path leads east into the forest.",
                exits = listOf(Exit(PATH)),
                items = setOf(LANTERN, COIN),
            ),
            Location(
                PATH, "Old Forest Path",
                "A narrow path under ancient oaks. Herbs grow between the roots. West is the village, east the chapel ruins.",
                exits = listOf(Exit(GREEN), Exit(CHAPEL)),
                items = setOf(HERBS),
            ),
            Location(
                CHAPEL, "Ruined Chapel",
                "Broken walls, a collapsed roof, and in the middle a stone staircase going down into darkness.",
                exits = listOf(Exit(PATH), Exit(CRYPT)),
                npcs = setOf(SNIKT),
            ),
            Location(
                CRYPT, "Flooded Crypt",
                "Ankle-deep black water between rows of sarcophagi; one is cracked open. An iron door is set in the far wall.",
                exits = listOf(Exit(CHAPEL), Exit(VAULT, locked = true)),
                items = setOf(KEY),
            ),
            Location(
                VAULT, "Saint's Vault",
                "A dry, silent vault. On a pedestal, a stone glows with a soft silver light.",
                exits = listOf(Exit(CRYPT)),
                items = setOf(MOONSTONE),
            ),
        ).associateBy { it.id },
        items = listOf(
            Item(LANTERN, "Lantern", "An oil lantern, lit. Its flame dances in the wind."),
            Item(COIN, "Silver coin", "A shiny silver coin with the village's crest."),
            Item(HERBS, "Healing herbs", "A handful of bitter herbs that close wounds.", use = ItemUse.Heal(6)),
            Item(KEY, "Iron key", "A heavy iron key, cold to the touch.", use = ItemUse.UnlockExit(from = CRYPT, to = VAULT)),
            Item(MOONSTONE, "Moonstone", "The village's sacred stone, glowing with silver light."),
        ).associateBy { it.id },
        npcs = listOf(
            Npc(
                SNIKT, "Snikt the goblin",
                persona = "A scrawny, greedy goblin with a rusty spear who guards the crypt stairs. Cowardly but proud, " +
                    "talks about himself in the third person, loves shiny things.",
                facts = listOf(
                    "The crypt below is flooded and the vault's iron door needs the iron key.",
                    "The iron key is in the crypt, inside the cracked sarcophagus.",
                    "Snikt lets anyone pass for something shiny, like a silver coin.",
                    "Snikt is terrified of fire.",
                ),
            ),
        ).associateBy { it.id },
    )
}
