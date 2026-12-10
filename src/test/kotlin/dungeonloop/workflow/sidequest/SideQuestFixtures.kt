package dungeonloop.workflow.sidequest

import dungeonloop.adventure.ExitDoc
import dungeonloop.adventure.ItemDoc
import dungeonloop.adventure.LocationDoc
import dungeonloop.adventure.NpcDoc
import dungeonloop.cli.SampleWorld
import dungeonloop.domain.GameState
import dungeonloop.llm.LlmRequest
import dungeonloop.llm.LlmResponse
import dungeonloop.llm.Scripted
import kotlinx.serialization.json.Json

/** A side quest as the two steps would return it, for the sample world with the player on the village green. */
object SideQuestFixtures {
    private val json = Json { encodeDefaults = true }

    val state: GameState = GameState.start(SampleWorld.english)

    val idea = IdeaDoc(
        title = "The Widow's Ring",
        hook = "By the old well, a widow weeps: her wedding ring slipped into the dark water.",
        objective = "Find the widow's ring at the bottom of the well and give it back to her.",
    )

    val area = AreaDoc(
        locations = listOf(
            LocationDoc("old_well", "Old Well", "A mossy stone well behind the cottages.", listOf(ExitDoc("village_green"), ExitDoc("well_bottom"))),
            LocationDoc("well_bottom", "Bottom of the Well", "Cold water up to your knees, and something glinting.", listOf(ExitDoc("old_well"))),
        ),
        items = listOf(
            ItemDoc("widow_ring", "Widow's ring", "A thin gold ring, worn smooth.", "well_bottom"),
            ItemDoc("bucket_rope", "Bucket rope", "A long, frayed rope.", "old_well"),
        ),
        npcs = listOf(
            NpcDoc(
                "widow_mara", "Mara the widow", "old_well",
                persona = "A grieving widow, sharp-tongued when afraid, warm once trusted.",
                facts = listOf("The rope by the well can hold a grown man.", "Her husband carved the ring's inside."),
            ),
        ),
    )

    /** The second item reuses an id of the sample world. */
    val clashing = area.copy(items = area.items.map { if (it.id == "bucket_rope") it.copy(id = "lantern") else it })

    /** The same item id twice. */
    val duplicated = area.copy(items = area.items + area.items.first().copy(name = "Another ring"))

    fun encode(idea: IdeaDoc) = json.encodeToString(IdeaDoc.serializer(), idea)
    fun encode(area: AreaDoc) = json.encodeToString(AreaDoc.serializer(), area)

    /** Answers each step of the side quest forge from the given functions (by caller component and attempt). */
    fun answer(
        idea: (Int) -> String = { encode(SideQuestFixtures.idea) },
        area: (Int) -> String = { encode(SideQuestFixtures.area) },
    ): (LlmRequest) -> LlmResponse = { request ->
        val attempt = request.caller.iteration ?: 1
        Scripted.json(
            when (request.caller.component) {
                "sidequest.idea" -> idea(attempt)
                "sidequest.area" -> area(attempt)
                else -> error("unexpected caller ${request.caller}")
            },
        )
    }
}
