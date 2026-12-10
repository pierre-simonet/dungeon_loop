package dungeonloop.workflow.forge

import dungeonloop.adventure.AdventureDoc
import dungeonloop.i18n.Language

/**
 * The Forge's prompts. They state the same rules the gates enforce, so most answers pass the
 * first time; the gates stay the authority (the model can still get it wrong).
 */
internal object ForgePrompts {

    private const val IDS = "Ids are snake_case: lowercase letters, digits and underscores, starting with a letter, at most 40 characters."

    private val WORLD_RULES = """
        |World rules (a program checks every one of them, and rejects the answer otherwise):
        |- $IDS
        |- 5 to 8 locations (never fewer than 4 or more than 10), each with 1 to 4 exits. Every exit exists in both
        |  directions with the same "locked" value: if A has an exit to B, B has an exit to A.
        |- Every location can be reached from the start when locks are ignored.
        |- Exactly one locked exit: the adventure's puzzle. Its key is an item placed on the player's side of the door.
        |- Location names: at most 60 characters. Descriptions: 1 to 4 sentences, second person, no exits listed.
        """.trimMargin()

    private val PLACEMENT_RULES = """
        |Placement rules (checked by a program):
        |- $IDS Item and NPC ids must not reuse location ids.
        |- 3 to 8 items, each placed in an existing location. Item names at most 60 characters, descriptions 1-2 sentences.
        |- The quest goal: carry one item (the goal item) to one location (the goal location). The goal item must NOT start
        |  in the goal location, and it should lie beyond the locked exit.
        |- The key: one item with use {"kind":"unlock_exit","from":A,"to":B} where A<->B is the locked exit.
        |- Optional uses: {"kind":"heal","amount":1-10} (consumed when used) or {"kind":"set_flag","key":snake_case,"value":text}.
        |  Items with no mechanical effect have no "use".
        |- 2 or 3 NPCs (never more than 6), each placed in an existing location. Their "role" is one sentence: who they are and what they want.
        """.trimMargin()

    fun premiseSystem(language: Language = Language.EN) = language.appendTo(
        """
        |You are the premise writer of the Adventure Forge, which generates short text adventures (15 to 30 minutes of play)
        |for a Game Master AI. Answer with JSON only, following the schema.
        """.trimMargin(),
    )

    fun premise(theme: String) = """
        |Theme (from the player): "$theme"
        |
        |Write the premise of an adventure on this theme:
        |- title: at most 80 characters.
        |- setting: where and when, one or two sentences.
        |- tone: a few words (e.g. "eerie, melancholic").
        |- intro: what the player reads first, 2 to 4 sentences, second person, ending with what they must do.
        |- quest: one sentence of the form "bring <a specific object> to <a specific place>".
        """.trimMargin()

    /** Map, placement and fixer: everything that writes the world's names and descriptions. */
    fun designerSystem(language: Language = Language.EN) = language.appendTo(
        """
        |You are the level designer of the Adventure Forge. You turn a premise into a small, coherent, solvable world for a
        |text adventure run by a Game Master AI. Answer with JSON only, following the schema.
        """.trimMargin(),
    )

    fun map(premise: String) = """
        |Premise:
        |$premise
        |
        |Design the map: the start location and every location with its exits.
        |
        |$WORLD_RULES
        """.trimMargin()

    fun placement(premise: String, map: String) = """
        |Premise:
        |$premise
        |
        |Map (fixed: do not change it):
        |$map
        |
        |Place the items and NPCs, and define the quest goal (its description is one sentence for the player).
        |
        |$PLACEMENT_RULES
        """.trimMargin()

    fun personaSystem(language: Language = Language.EN) = language.appendTo(
        """
        |You write NPC personas for a Game Master AI who will voice them in a text adventure. Answer with JSON only,
        |following the schema.
        """.trimMargin(),
    )

    fun persona(adventureSummary: String, npcName: String, npcId: String, role: String, location: String) = """
        |Adventure:
        |$adventureSummary
        |
        |NPC: $npcName (id $npcId), found in location '$location'. Role: $role
        |
        |Write:
        |- persona: 2 to 4 sentences: voice, manner, what they want, how they react to the player. At most 800 characters.
        |- facts: 2 to 5 short facts this NPC knows and can share, at most 300 characters each. At least one fact must be a
        |  useful hint about the puzzle (the locked exit, its key or the goal item), told in the NPC's own way.
        """.trimMargin()

    val criticSystem = """
        |You are a demanding playtester reviewing text adventures before release. Be honest: a 7 means good enough to
        |ship, a 9 is excellent. Answer with JSON only, following the schema.
        """.trimMargin()

    fun critic(adventure: String) = """
        |Adventure (JSON):
        |$adventure
        |
        |A program has already verified the mechanics: ids, exits, placements, and that the goal item can be reached and
        |carried to the goal location. Judge what a program cannot:
        |- coherence (1-10): do the places, items, NPCs and quest fit together and fit the premise?
        |- fun (1-10): is it evocative and interesting to explore?
        |- solvability (1-10): can a player FIGURE OUT the solution from descriptions and NPC facts (is the key hinted)?
        |- feedback: at most 5 concrete changes that would raise the lowest scores, each naming the ids to change.
        |  Empty if there is nothing worth changing.
        """.trimMargin()

    fun fixer(adventure: String, feedback: List<String>) = """
        |Adventure (JSON):
        |$adventure
        |
        |A playtester asked for these changes:
        |${feedback.joinToString("\n") { "- $it" }}
        |
        |Return the complete revised adventure. Apply the changes, keep what works, keep ids stable unless a change
        |requires otherwise. Every NPC keeps a persona (at most 800 characters) and 2 to 5 facts.
        |
        |$WORLD_RULES
        |
        |$PLACEMENT_RULES
        """.trimMargin()

    /** A short summary of the adventure, given to each persona call (so they can run in parallel). */
    fun summary(doc: AdventureDoc): String {
        val locked = doc.locations.flatMap { l -> l.exits.filter { it.locked }.map { "${l.id} <-> ${it.to}" } }.distinct().take(1)
        val key = doc.items.firstOrNull { it.use?.kind == dungeonloop.adventure.ItemUseDoc.Kind.UNLOCK_EXIT }
        return """
            |Title: ${doc.title}
            |Intro: ${doc.intro}
            |Quest: ${doc.goal.description} (goal item '${doc.goal.item}', goal location '${doc.goal.location}')
            |Locations: ${doc.locations.joinToString { "${it.id} (${it.name})" }}
            |Locked exit: ${locked.joinToString().ifEmpty { "none" }}; its key: ${key?.let { "${it.id}, in ${it.location}" } ?: "none"}
            |Items: ${doc.items.joinToString { "${it.id} in ${it.location}" }}
            |Other NPCs: ${doc.npcs.joinToString { "${it.name} in ${it.location}" }}
            """.trimMargin()
    }
}
