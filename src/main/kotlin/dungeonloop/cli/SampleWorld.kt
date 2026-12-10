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
import dungeonloop.i18n.Language

/**
 * The built-in adventure, in English and in French: one structure, two texts.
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

    /** What the player reads in one language: the structure (ids, exits, lock, item uses) is built once, in [build]. */
    private data class Texts(
        val title: String,
        val intro: String,
        val goal: String,
        val locations: Map<LocationId, Words>,
        val items: Map<ItemId, Words>,
        val snikt: Words,
        val sniktFacts: List<String>,
    )

    /** A name and its text: a description, or a persona for an NPC. */
    private data class Words(val name: String, val text: String)

    val english: World = build(
        Texts(
            title = "The Moonstone of Brackenford",
            intro = "The village of Brackenford has gone dark since the Moonstone was stolen from its shrine. " +
                "Rumour says it was hidden in the vault beneath the ruined chapel, past the old forest. " +
                "You stand on the village green at dusk, ready to bring it home.",
            goal = "Bring the Moonstone back to Brackenford's village green.",
            locations = mapOf(
                GREEN to Words(
                    "Brackenford Green",
                    "A small village green around an empty shrine. Worried villagers watch from their doorways. A path leads east into the forest.",
                ),
                PATH to Words(
                    "Old Forest Path",
                    "A narrow path under ancient oaks. Herbs grow between the roots. West is the village, east the chapel ruins.",
                ),
                CHAPEL to Words("Ruined Chapel", "Broken walls, a collapsed roof, and in the middle a stone staircase going down into darkness."),
                CRYPT to Words(
                    "Flooded Crypt",
                    "Ankle-deep black water between rows of sarcophagi; one is cracked open. An iron door is set in the far wall.",
                ),
                VAULT to Words("Saint's Vault", "A dry, silent vault. On a pedestal, a stone glows with a soft silver light."),
            ),
            items = mapOf(
                LANTERN to Words("Lantern", "An oil lantern, lit. Its flame dances in the wind."),
                COIN to Words("Silver coin", "A shiny silver coin with the village's crest."),
                HERBS to Words("Healing herbs", "A handful of bitter herbs that close wounds."),
                KEY to Words("Iron key", "A heavy iron key, cold to the touch."),
                MOONSTONE to Words("Moonstone", "The village's sacred stone, glowing with silver light."),
            ),
            snikt = Words(
                "Snikt the goblin",
                "A scrawny, greedy goblin with a rusty spear who guards the crypt stairs. Cowardly but proud, " +
                    "talks about himself in the third person, loves shiny things.",
            ),
            sniktFacts = listOf(
                "The crypt below is flooded and the vault's iron door needs the iron key.",
                "The iron key is in the crypt, inside the cracked sarcophagus.",
                "Snikt lets anyone pass for something shiny, like a silver coin.",
                "Snikt is terrified of fire.",
            ),
        ),
    )

    /** The same adventure for French players. Straight apostrophes: they print on every console code page. */
    val french: World = build(
        Texts(
            title = "La Pierre de Lune de Brackenford",
            intro = "Le village de Brackenford est plongé dans l'ombre depuis qu'on a volé la Pierre de Lune dans son sanctuaire. " +
                "On murmure qu'elle a été cachée dans le caveau sous la chapelle en ruine, au-delà de la vieille forêt. " +
                "Au crépuscule, vous vous tenez sur la place du village : il est temps de la ramener.",
            goal = "Rapporter la Pierre de Lune sur la place du village de Brackenford.",
            locations = mapOf(
                GREEN to Words(
                    "Place de Brackenford",
                    "Une petite place de village autour d'un sanctuaire vide. Des villageois inquiets observent depuis le pas de leur porte. " +
                        "Un chemin part vers l'est, dans la forêt.",
                ),
                PATH to Words(
                    "Vieux chemin forestier",
                    "Un sentier étroit sous des chênes centenaires. Des herbes poussent entre les racines. " +
                        "À l'ouest, le village ; à l'est, les ruines de la chapelle.",
                ),
                CHAPEL to Words(
                    "Chapelle en ruine",
                    "Des murs effondrés, un toit écroulé et, au milieu, un escalier de pierre qui s'enfonce dans l'obscurité.",
                ),
                CRYPT to Words(
                    "Crypte inondée",
                    "Une eau noire jusqu'aux chevilles entre des rangées de sarcophages ; l'un d'eux est fendu. " +
                        "Une porte de fer est scellée dans le mur du fond.",
                ),
                VAULT to Words("Caveau du saint", "Un caveau sec et silencieux. Sur un piédestal, une pierre brille d'une douce lumière argentée."),
            ),
            items = mapOf(
                LANTERN to Words("Lanterne", "Une lanterne à huile, allumée. Sa flamme danse dans le vent."),
                COIN to Words("Pièce d'argent", "Une pièce d'argent brillante, frappée aux armes du village."),
                HERBS to Words("Herbes médicinales", "Une poignée d'herbes amères qui referment les plaies."),
                KEY to Words("Clé de fer", "Une lourde clé de fer, froide au toucher."),
                MOONSTONE to Words("Pierre de Lune", "La pierre sacrée du village, qui brille d'une lumière argentée."),
            ),
            snikt = Words(
                "Snikt le gobelin",
                "Un gobelin maigre et cupide, armé d'une lance rouillée, qui garde l'escalier de la crypte. Lâche mais fier, " +
                    "il parle de lui à la troisième personne et adore tout ce qui brille.",
            ),
            sniktFacts = listOf(
                "La crypte, en bas, est inondée, et la porte de fer du caveau ne s'ouvre qu'avec la clé de fer.",
                "La clé de fer est dans la crypte, à l'intérieur du sarcophage fendu.",
                "Snikt laisse passer n'importe qui contre quelque chose de brillant, comme une pièce d'argent.",
                "Snikt a une peur bleue du feu.",
            ),
        ),
    )

    fun world(language: Language): World = when (language) {
        Language.EN -> english
        Language.FR -> french
    }

    private fun build(t: Texts): World {
        fun location(id: LocationId, exits: List<Exit>, items: Set<ItemId> = emptySet(), npcs: Set<NpcId> = emptySet()) =
            t.locations.getValue(id).let { Location(id, it.name, it.text, exits, items, npcs) }
        fun item(id: ItemId, use: ItemUse? = null) = t.items.getValue(id).let { Item(id, it.name, it.text, use) }

        return World(
            title = t.title,
            intro = t.intro,
            start = GREEN,
            goal = QuestGoal(t.goal, item = MOONSTONE, location = GREEN),
            locations = listOf(
                location(GREEN, listOf(Exit(PATH)), items = setOf(LANTERN, COIN)),
                location(PATH, listOf(Exit(GREEN), Exit(CHAPEL)), items = setOf(HERBS)),
                location(CHAPEL, listOf(Exit(PATH), Exit(CRYPT)), npcs = setOf(SNIKT)),
                location(CRYPT, listOf(Exit(CHAPEL), Exit(VAULT, locked = true)), items = setOf(KEY)),
                location(VAULT, listOf(Exit(CRYPT)), items = setOf(MOONSTONE)),
            ).associateBy { it.id },
            items = listOf(
                item(LANTERN),
                item(COIN),
                item(HERBS, use = ItemUse.Heal(6)),
                item(KEY, use = ItemUse.UnlockExit(from = CRYPT, to = VAULT)),
                item(MOONSTONE),
            ).associateBy { it.id },
            npcs = mapOf(SNIKT to Npc(SNIKT, t.snikt.name, persona = t.snikt.text, facts = t.sniktFacts)),
        )
    }
}
