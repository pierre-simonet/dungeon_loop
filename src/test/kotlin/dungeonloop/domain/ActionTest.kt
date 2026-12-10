package dungeonloop.domain

import dungeonloop.domain.TestWorld.CELLAR
import dungeonloop.domain.TestWorld.GUARD
import dungeonloop.domain.TestWorld.HALL
import dungeonloop.domain.TestWorld.KEY
import dungeonloop.domain.TestWorld.POTION
import dungeonloop.domain.TestWorld.ROCK
import dungeonloop.domain.TestWorld.VAULT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ActionTest {

    private val start = TestWorld.start(hp = 6)

    /** In the cellar, carrying the key and the rock: every rule has something to work on. */
    private val inCellar = start.copy(player = start.player.copy(location = CELLAR, inventory = setOf(KEY, ROCK)))

    @Test
    fun `move dispatches to the move rule`() {
        assertThat(start.apply(Action.Move(CELLAR))).isEqualTo(start.move(CELLAR))
        assertThat(start.apply(Action.Move(CELLAR)).ok().state.player.location).isEqualTo(CELLAR)
        assertThat(start.apply(Action.Move(VAULT)).violation()).isInstanceOf(RuleViolation.NotAdjacent::class.java)
    }

    @Test
    fun `take dispatches to the take rule`() {
        assertThat(start.apply(Action.Take(POTION))).isEqualTo(start.take(POTION))
        assertThat(start.apply(Action.Take(POTION)).ok().event).isEqualTo(GameEvent.ItemTaken(POTION, HALL))
        assertThat(start.apply(Action.Take(KEY)).violation()).isInstanceOf(RuleViolation.ItemNotHere::class.java)
    }

    @Test
    fun `use dispatches to the use rule, with its target`() {
        val unlock = inCellar.apply(Action.Use(KEY, "iron door"))

        assertThat(unlock).isEqualTo(inCellar.use(KEY, "iron door"))
        assertThat((unlock.ok().event as GameEvent.ItemUsed).target).isEqualTo("iron door")
        assertThat(start.apply(Action.Use(KEY, null)).violation()).isInstanceOf(RuleViolation.ItemNotInInventory::class.java)
    }

    @Test
    fun `give dispatches to the give rule`() {
        assertThat(inCellar.apply(Action.Give(ROCK, GUARD))).isEqualTo(inCellar.give(ROCK, GUARD))
        assertThat(inCellar.apply(Action.Give(ROCK, GUARD)).ok().event).isEqualTo(GameEvent.ItemGiven(ROCK, GUARD))
        assertThat(start.apply(Action.Give(ROCK, GUARD)).violation()).isInstanceOf(RuleViolation.ItemNotInInventory::class.java)
    }

    @Test
    fun `change_hp dispatches to the changeHp rule`() {
        assertThat(start.apply(Action.ChangeHp(-3, "goblin bite"))).isEqualTo(start.changeHp(-3, "goblin bite"))
        assertThat(start.apply(Action.ChangeHp(-3, "goblin bite")).ok().event).isEqualTo(GameEvent.HpChanged(6, 3, "goblin bite"))
        assertThat(start.apply(Action.ChangeHp(0, "nothing")).violation()).isInstanceOf(RuleViolation.InvalidHpDelta::class.java)
    }

    @Test
    fun `set_flag dispatches to the setFlag rule`() {
        assertThat(start.apply(Action.SetFlag("guard_bribed", "true"))).isEqualTo(start.setFlag("guard_bribed", "true"))
        assertThat(start.apply(Action.SetFlag("guard_bribed", "true")).ok().state.flags).containsEntry("guard_bribed", "true")
        assertThat(start.apply(Action.SetFlag("Bad Key", "true")).violation()).isInstanceOf(RuleViolation.InvalidFlag::class.java)
    }

    @Test
    fun `describe gives a short, readable form of each action`() {
        assertThat(Action.Move(LocationId("forest_path")).describe()).isEqualTo("move forest_path")
        assertThat(Action.Take(ItemId("lantern")).describe()).isEqualTo("take lantern")
        assertThat(Action.Use(ItemId("iron_key"), null).describe()).isEqualTo("use iron_key")
        assertThat(Action.Use(ItemId("iron_key"), "iron door").describe()).isEqualTo("use iron_key on 'iron door'")
        assertThat(Action.Give(ItemId("silver_coin"), NpcId("snikt")).describe()).isEqualTo("give silver_coin to snikt")
        assertThat(Action.ChangeHp(-3, "goblin bite").describe()).isEqualTo("change_hp -3 (goblin bite)")
        assertThat(Action.ChangeHp(4, "herbs").describe()).isEqualTo("change_hp +4 (herbs)")
        assertThat(Action.SetFlag("goblin_bribed", "true").describe()).isEqualTo("set_flag goblin_bribed=true")
    }
}
