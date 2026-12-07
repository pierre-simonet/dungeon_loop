package dungeonloop.domain

/**
 * A tiny world for rule tests:
 *
 *   hall <-> cellar <-(locked by key)-> vault
 *
 * key and stone in the cellar's neighbourhood, a healing potion in the hall, a guard NPC in the cellar.
 * Goal: bring the stone back to the hall.
 */
object TestWorld {
    val HALL = LocationId("hall")
    val CELLAR = LocationId("cellar")
    val VAULT = LocationId("vault")

    val KEY = ItemId("key")
    val STONE = ItemId("stone")
    val POTION = ItemId("potion")
    val ROCK = ItemId("rock")

    val GUARD = NpcId("guard")

    fun world(): World = World(
        title = "Test Keep",
        intro = "A small keep for tests.",
        start = HALL,
        goal = QuestGoal("Bring the stone back to the hall.", item = STONE, location = HALL),
        locations = listOf(
            Location(HALL, "Hall", "A draughty hall.", exits = listOf(Exit(CELLAR)), items = setOf(POTION, ROCK)),
            Location(
                CELLAR, "Cellar", "A damp cellar.",
                exits = listOf(Exit(HALL), Exit(VAULT, locked = true)),
                items = setOf(KEY),
                npcs = setOf(GUARD),
            ),
            Location(VAULT, "Vault", "A cold vault.", exits = listOf(Exit(CELLAR)), items = setOf(STONE)),
        ).associateBy { it.id },
        items = listOf(
            Item(KEY, "Key", "An iron key.", use = ItemUse.UnlockExit(from = CELLAR, to = VAULT)),
            Item(STONE, "Stone", "The precious stone."),
            Item(POTION, "Potion", "Heals a little.", use = ItemUse.Heal(5)),
            Item(ROCK, "Rock", "Just a rock."),
        ).associateBy { it.id },
        npcs = listOf(
            Npc(GUARD, "Guard", persona = "Gruff and bored.", facts = listOf("The key opens the vault.")),
        ).associateBy { it.id },
    )

    fun start(hp: Int = 10, maxHp: Int = 10): GameState =
        GameState.start(world(), maxHp = maxHp).let { it.copy(player = it.player.copy(hp = hp)) }
}

fun <T> RuleResult<T>.ok(): T = when (this) {
    is RuleResult.Ok -> value
    is RuleResult.Violated -> throw AssertionError("expected Ok but was violation: ${violation.message}")
}

fun RuleResult<*>.violation(): RuleViolation = when (this) {
    is RuleResult.Ok -> throw AssertionError("expected a violation but was Ok: $value")
    is RuleResult.Violated -> violation
}
