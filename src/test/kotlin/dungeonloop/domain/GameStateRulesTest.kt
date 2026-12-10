package dungeonloop.domain

import dungeonloop.domain.TestWorld.CELLAR
import dungeonloop.domain.TestWorld.GUARD
import dungeonloop.domain.TestWorld.HALL
import dungeonloop.domain.TestWorld.KEY
import dungeonloop.domain.TestWorld.POTION
import dungeonloop.domain.TestWorld.ROCK
import dungeonloop.domain.TestWorld.STONE
import dungeonloop.domain.TestWorld.VAULT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class GameStateRulesTest {

    @Nested
    inner class Moving {
        @Test
        fun `moves to an adjacent location`() {
            val change = TestWorld.start().move(CELLAR).ok()

            assertThat(change.state.player.location).isEqualTo(CELLAR)
            assertThat(change.event).isEqualTo(GameEvent.Moved(from = HALL, to = CELLAR))
        }

        @Test
        fun `rejects a non-adjacent location and lists the exits`() {
            val violation = TestWorld.start().move(VAULT).violation()

            assertThat(violation).isEqualTo(RuleViolation.NotAdjacent(from = HALL, to = VAULT, exits = listOf(CELLAR)))
            assertThat(violation.message).contains("cellar")
        }

        @Test
        fun `rejects an unknown location`() {
            val violation = TestWorld.start().move(LocationId("moon")).violation()

            assertThat(violation).isInstanceOf(RuleViolation.UnknownLocation::class.java)
        }

        @Test
        fun `rejects a locked exit`() {
            val inCellar = TestWorld.start().move(CELLAR).ok().state

            assertThat(inCellar.move(VAULT).violation())
                .isEqualTo(RuleViolation.ExitLocked(from = CELLAR, to = VAULT))
        }

        @Test
        fun `the right key unlocks the exit`() {
            val inCellar = TestWorld.start().move(CELLAR).ok().state
            val withKey = inCellar.take(KEY).ok().state

            val unlocked = withKey.use(KEY, target = "vault door").ok()

            assertThat(unlocked.event).isInstanceOf(GameEvent.ItemUsed::class.java)
            assertThat(unlocked.state.move(VAULT).ok().state.player.location).isEqualTo(VAULT)
        }
    }

    @Nested
    inner class Items {
        @Test
        fun `takes an item that is here`() {
            val change = TestWorld.start().take(POTION).ok()

            assertThat(change.state.player.inventory).containsExactly(POTION)
            assertThat(change.state.currentLocation.items).doesNotContain(POTION)
            assertThat(change.event).isEqualTo(GameEvent.ItemTaken(item = POTION, from = HALL))
        }

        @Test
        fun `rejects an item that is not here and lists what is visible`() {
            val violation = TestWorld.start().take(KEY).violation()

            assertThat(violation).isEqualTo(RuleViolation.ItemNotHere(item = KEY, location = HALL, visible = listOf(POTION, ROCK)))
        }

        @Test
        fun `rejects an unknown item`() {
            assertThat(TestWorld.start().take(ItemId("sword")).violation())
                .isInstanceOf(RuleViolation.UnknownItem::class.java)
        }

        @Test
        fun `cannot use an item that is not in the inventory`() {
            assertThat(TestWorld.start().use(POTION, target = null).violation())
                .isEqualTo(RuleViolation.ItemNotInInventory(item = POTION, inventory = emptyList()))
        }

        @Test
        fun `cannot use a key away from its door`() {
            val withKey = TestWorld.start().move(CELLAR).ok().state.take(KEY).ok().state
            val backInHall = withKey.move(HALL).ok().state

            assertThat(backInHall.use(KEY, target = null).violation())
                .isEqualTo(RuleViolation.NotUsableHere(item = KEY, location = HALL, usableAt = listOf(CELLAR, VAULT)))
        }

        @Test
        fun `an item without a mechanical effect can still be used`() {
            val withRock = TestWorld.start().take(ROCK).ok().state

            val change = withRock.use(ROCK, target = "guard").ok()

            assertThat(change.state).isEqualTo(withRock)
            assertThat(change.event).isEqualTo(GameEvent.ItemUsed(ROCK, target = "guard", effect = "no mechanical effect"))
        }

        @Test
        fun `a healing item heals, is clamped to max HP and is consumed`() {
            val hurt = TestWorld.start(hp = 7, maxHp = 10).take(POTION).ok().state

            val change = hurt.use(POTION, target = null).ok()

            assertThat(change.state.player.hp).isEqualTo(10)
            assertThat(change.state.player.inventory).doesNotContain(POTION)
        }
    }

    @Nested
    inner class Giving {
        private fun at(location: LocationId, carrying: Set<ItemId>, hp: Int = 10): GameState =
            TestWorld.start(hp = hp).let { it.copy(player = it.player.copy(location = location, inventory = carrying)) }

        @Test
        fun `gives an item to an NPC who is here, and the item leaves play`() {
            val before = TestWorld.start().take(ROCK).ok().state.move(CELLAR).ok().state

            val change = before.give(ROCK, GUARD).ok()

            assertThat(change.state.player.inventory).doesNotContain(ROCK)
            assertThat(change.state.world).isEqualTo(before.world)
            assertThat(change.event).isEqualTo(GameEvent.ItemGiven(item = ROCK, npc = GUARD))
        }

        @Test
        fun `cannot give an item the player does not carry`() {
            assertThat(at(CELLAR, carrying = emptySet()).give(ROCK, GUARD).violation())
                .isEqualTo(RuleViolation.ItemNotInInventory(item = ROCK, inventory = emptyList()))
        }

        @Test
        fun `cannot give to an unknown NPC, and lists who is here`() {
            assertThat(at(CELLAR, carrying = setOf(ROCK)).give(ROCK, NpcId("dragon")).violation())
                .isEqualTo(RuleViolation.UnknownNpc(npc = NpcId("dragon"), present = listOf(GUARD)))
        }

        @Test
        fun `cannot give to an NPC who is elsewhere`() {
            assertThat(at(HALL, carrying = setOf(ROCK)).give(ROCK, GUARD).violation())
                .isEqualTo(RuleViolation.NpcNotHere(npc = GUARD, location = HALL, present = emptyList()))
        }

        @Test
        fun `refuses to give away the quest item and says why`() {
            val violation = at(CELLAR, carrying = setOf(STONE)).give(STONE, GUARD).violation()

            assertThat(violation).isEqualTo(RuleViolation.QuestItemNeeded(STONE))
            assertThat(violation.message).contains("quest", "goal location")
        }

        @Test
        fun `a dead player cannot give anything`() {
            assertThat(at(CELLAR, carrying = setOf(ROCK), hp = 0).give(ROCK, GUARD).violation())
                .isInstanceOf(RuleViolation.GameIsOver::class.java)
        }
    }

    @Nested
    inner class HitPoints {
        @Test
        fun `damage and healing are clamped between 0 and max`() {
            val state = TestWorld.start(hp = 5, maxHp = 10)

            assertThat(state.changeHp(+20, "rest").ok().state.player.hp).isEqualTo(10)
            assertThat(state.changeHp(-20, "fall").ok().state.player.hp).isEqualTo(0)
        }

        @Test
        fun `records old and new HP with the reason`() {
            val change = TestWorld.start(hp = 5).changeHp(-3, "goblin bite").ok()

            assertThat(change.event).isEqualTo(GameEvent.HpChanged(old = 5, new = 2, reason = "goblin bite"))
        }

        @Test
        fun `rejects absurd deltas`() {
            assertThat(TestWorld.start().changeHp(0, "nothing").violation()).isInstanceOf(RuleViolation.InvalidHpDelta::class.java)
            assertThat(TestWorld.start().changeHp(1_000, "god mode").violation()).isInstanceOf(RuleViolation.InvalidHpDelta::class.java)
        }

        @Test
        fun `a dead player cannot act`() {
            val dead = TestWorld.start(hp = 3).changeHp(-3, "trap").ok().state

            assertThat(dead.player.isDead).isTrue()
            assertThat(dead.isOver).isTrue()
            assertThat(dead.move(CELLAR).violation()).isInstanceOf(RuleViolation.GameIsOver::class.java)
            assertThat(dead.take(POTION).violation()).isInstanceOf(RuleViolation.GameIsOver::class.java)
        }
    }

    @Nested
    inner class FlagsNpcsAndQuest {
        @Test
        fun `sets a quest flag`() {
            val change = TestWorld.start().setFlag("guard_bribed", "true").ok()

            assertThat(change.state.flags).containsEntry("guard_bribed", "true")
            assertThat(change.event).isEqualTo(GameEvent.FlagSet("guard_bribed", "true"))
        }

        @Test
        fun `rejects malformed flag keys`() {
            assertThat(TestWorld.start().setFlag("Not A Key!", "x").violation())
                .isInstanceOf(RuleViolation.InvalidFlag::class.java)
        }

        @Test
        fun `finds an NPC only where they are`() {
            assertThat(TestWorld.start().npcHere(GUARD).violation())
                .isEqualTo(RuleViolation.NpcNotHere(npc = GUARD, location = HALL, present = emptyList()))
            assertThat(TestWorld.start().move(CELLAR).ok().state.npcHere(GUARD).ok().name).isEqualTo("Guard")
        }

        @Test
        fun `the quest is complete when the goal item reaches the goal location`() {
            val withStone = TestWorld.start()
                .move(CELLAR).ok().state
                .take(KEY).ok().state
                .use(KEY, target = null).ok().state
                .move(VAULT).ok().state
                .take(STONE).ok().state

            assertThat(withStone.isQuestComplete).isFalse()

            val home = withStone.move(CELLAR).ok().state.move(HALL).ok().state

            assertThat(home.isQuestComplete).isTrue()
            assertThat(home.isOver).isTrue()
        }
    }
}
