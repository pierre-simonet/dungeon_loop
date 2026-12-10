package dungeonloop.workflow.forge

import dungeonloop.adventure.AdventureDoc
import dungeonloop.adventure.ExitDoc
import dungeonloop.adventure.GoalDoc
import dungeonloop.adventure.ItemDoc
import dungeonloop.adventure.ItemUseDoc
import dungeonloop.adventure.LocationDoc
import dungeonloop.adventure.NpcDoc
import kotlinx.serialization.json.Json

/** A small valid adventure, as the Forge's steps would return it. */
object ForgeFixtures {
    private val json = Json { encodeDefaults = true }

    val premise = PremiseDoc(
        title = "The Drowned Lamp",
        setting = "A storm-battered lighthouse island, 1890.",
        tone = "eerie",
        intro = "You wash up on the island at dusk. The great lamp is dark. Relight it before the ships come.",
        quest = "Bring the lens to the lamp room.",
    )

    private fun loc(id: String, vararg exits: ExitDoc) = LocationDoc(id, id.replace('_', ' '), "You are in the $id.", exits.toList())

    val map = MapDoc(
        start = "dock",
        locations = listOf(
            loc("dock", ExitDoc("keeper_house")),
            loc("keeper_house", ExitDoc("dock"), ExitDoc("lamp_room"), ExitDoc("cellar")),
            loc("lamp_room", ExitDoc("keeper_house")),
            loc("cellar", ExitDoc("keeper_house"), ExitDoc("vault", locked = true)),
            loc("vault", ExitDoc("cellar", locked = true)),
        ),
    )

    /** The dock has an exit to the keeper's house, but not the other way round. */
    val asymmetricMap = map.copy(locations = map.locations.map { if (it.id == "keeper_house") it.copy(exits = it.exits.drop(1)) else it })

    val placement = PlacementDoc(
        goal = GoalDoc("Bring the lens to the lamp room.", item = "lens", location = "lamp_room"),
        items = listOf(
            ItemDoc("brass_key", "Brass key", "A green-tarnished key.", "keeper_house", ItemUseDoc(ItemUseDoc.Kind.UNLOCK_EXIT, from = "cellar", to = "vault")),
            ItemDoc("lens", "Fresnel lens", "A heavy ring of glass prisms.", "vault"),
            ItemDoc("rope", "Rope", "Wet hemp rope.", "dock"),
        ),
        npcs = listOf(
            PlacedNpcDoc("keeper", "Old Maren", "keeper_house", "The last keeper, who lost the lens."),
            PlacedNpcDoc("gull", "A one-eyed gull", "dock", "A gull that steals shiny things."),
        ),
    )

    fun persona(npc: String) = PersonaDoc("A persona for $npc.", listOf("$npc knows the key hangs in the keeper's house.", "$npc fears the vault."))

    val adventure: AdventureDoc = assemble(premise, map, placement).let { doc ->
        doc.copy(npcs = doc.npcs.map { it.copy(persona = persona(it.id).persona, facts = persona(it.id).facts) })
    }

    fun revised(title: String) = adventure.copy(title = title)

    fun critic(score: Int, vararg feedback: String) = CriticDoc(score, score, score, feedback.toList())

    fun encode(premise: PremiseDoc) = json.encodeToString(PremiseDoc.serializer(), premise)
    fun encode(map: MapDoc) = json.encodeToString(MapDoc.serializer(), map)
    fun encode(placement: PlacementDoc) = json.encodeToString(PlacementDoc.serializer(), placement)
    fun encode(persona: PersonaDoc) = json.encodeToString(PersonaDoc.serializer(), persona)
    fun encode(critic: CriticDoc) = json.encodeToString(CriticDoc.serializer(), critic)
    fun encode(doc: AdventureDoc) = json.encodeToString(AdventureDoc.serializer(), doc)
}
