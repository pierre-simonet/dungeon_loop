package dungeonloop.adventure

import dungeonloop.cli.SampleWorld
import dungeonloop.domain.Exit
import dungeonloop.domain.Item
import dungeonloop.domain.ItemId
import dungeonloop.domain.ItemUse
import dungeonloop.domain.LocationId
import dungeonloop.domain.NpcId
import dungeonloop.domain.TestWorld
import dungeonloop.domain.World
import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class AdventureMapperTest {

    @Nested
    inner class RoundTrip {
        @Test
        fun `the sample world survives toDoc then toWorld unchanged`() {
            assertThat(SampleWorld.english.toDoc().toWorld()).isEqualTo(DocMapping.Mapped(SampleWorld.english))
        }

        @Test
        fun `the rule-test world survives toDoc then toWorld unchanged`() {
            val world = TestWorld.world()

            assertThat(world.toDoc().toWorld()).isEqualTo(DocMapping.Mapped(world))
        }

        @Test
        fun `every kind of item use survives the round trip`() {
            val world = TestWorld.world().let {
                it.copy(items = it.items + (TestWorld.ROCK to Item(TestWorld.ROCK, "Rock", "A rune rock.", ItemUse.SetFlag("rune_read", "yes"))))
            }

            assertThat(world.toDoc().toWorld()).isEqualTo(DocMapping.Mapped(world))
        }

        @Test
        fun `a doc survives toWorld then toDoc unchanged, order included`() {
            val doc = SampleWorld.english.toDoc()

            assertThat((doc.toWorld() as DocMapping.Mapped).world.toDoc()).isEqualTo(doc)
        }

        @Test
        fun `toDoc places each item and NPC where the world holds it`() {
            val doc = SampleWorld.english.toDoc()

            assertThat(doc.items.single { it.id == "iron_key" }.location).isEqualTo("crypt")
            assertThat(doc.items.single { it.id == "iron_key" }.use)
                .isEqualTo(ItemUseDoc(ItemUseDoc.Kind.UNLOCK_EXIT, from = "crypt", to = "vault"))
            assertThat(doc.items.single { it.id == "healing_herbs" }.use).isEqualTo(ItemUseDoc(ItemUseDoc.Kind.HEAL, amount = 6))
            assertThat(doc.npcs.single().location).isEqualTo("chapel_ruins")
            assertThat(doc.locations.first { it.id == "crypt" }.exits).containsExactly(ExitDoc("chapel_ruins"), ExitDoc("vault", locked = true))
        }
    }

    @Nested
    inner class ToWorld {
        @Test
        fun `builds each location's items and NPCs from their location fields`() {
            val world = mapped(doc())

            assertThat(world.locations.getValue(LocationId("hall")).npcs).containsExactly(NpcId("guard"))
            assertThat(world.locations.getValue(LocationId("hall")).items).containsExactly(ItemId("potion"))
            assertThat(world.locations.getValue(LocationId("cellar")).items).containsExactly(ItemId("key"), ItemId("stone"))
            assertThat(world.locations.getValue(LocationId("cellar")).npcs).isEmpty()
            assertThat(world.items.getValue(ItemId("key")).use).isEqualTo(ItemUse.UnlockExit(LocationId("cellar"), LocationId("hall")))
            assertThat(world.items.getValue(ItemId("potion")).use).isEqualTo(ItemUse.Heal(4))
            assertThat(world.start).isEqualTo(LocationId("hall"))
        }

        @Test
        fun `dangling ids are mapped through, the world validator judges them`() {
            val dangling = doc(
                start = "nowhere",
                goal = GoalDoc("Find the grail.", item = "grail", location = "attic"),
                locations = listOf(
                    LocationDoc("hall", "Hall", "A hall.", listOf(ExitDoc("ghost_room", locked = true))),
                    LocationDoc("cellar", "Cellar", "A cellar.", emptyList()),
                ),
                items = listOf(ItemDoc("key", "Key", "A key.", "cellar", ItemUseDoc(ItemUseDoc.Kind.UNLOCK_EXIT, from = "x", to = "y"))),
            )

            val world = mapped(dangling)

            assertThat(world.location(LocationId("hall")).exits).containsExactly(Exit(LocationId("ghost_room"), locked = true))
            assertThat(world.start).isEqualTo(LocationId("nowhere"))
            assertThat(world.goal.item).isEqualTo(ItemId("grail"))
            assertThat(world.items.getValue(ItemId("key")).use).isEqualTo(ItemUse.UnlockExit(LocationId("x"), LocationId("y")))
        }

        @Test
        fun `duplicate location ids are reported`() {
            val errors = errors(doc(locations = doc().locations + LocationDoc("hall", "Other hall", "Again.", emptyList())))

            assertThat(errors).containsExactly("duplicate location id 'hall' (used 2 times); every location id must be unique")
        }

        @Test
        fun `duplicate item ids are reported`() {
            val errors = errors(doc(items = doc().items + ItemDoc("key", "Spare key", "Another key.", "hall")))

            assertThat(errors).containsExactly("duplicate item id 'key' (used 2 times); every item id must be unique")
        }

        @Test
        fun `duplicate NPC ids are reported`() {
            val errors = errors(doc(npcs = doc().npcs + NpcDoc("guard", "Guard twin", "cellar", "Twin.", emptyList())))

            assertThat(errors).containsExactly("duplicate NPC id 'guard' (used 2 times); every NPC id must be unique")
        }

        @Test
        fun `an item placed in an unknown location is reported, never dropped`() {
            val errors = errors(doc(items = listOf(ItemDoc("key", "Key", "A key.", "cellarr"))))

            assertThat(errors).containsExactly("item 'key' is placed in unknown location 'cellarr'; known locations: hall, cellar")
        }

        @Test
        fun `an NPC placed in an unknown location is reported, never dropped`() {
            val errors = errors(doc(npcs = listOf(NpcDoc("guard", "Guard", "Hall", "Gruff.", emptyList()))))

            assertThat(errors).containsExactly("NPC 'guard' is placed in unknown location 'Hall'; known locations: hall, cellar")
        }

        @Test
        fun `unlock_exit without from or to is reported`() {
            val errors = errors(doc(items = listOf(ItemDoc("key", "Key", "A key.", "hall", ItemUseDoc(ItemUseDoc.Kind.UNLOCK_EXIT, from = "hall")))))

            assertThat(errors).containsExactly("item 'key': use kind 'unlock_exit' is missing 'to' (it needs 'from' and 'to')")
        }

        @Test
        fun `heal without amount is reported`() {
            val errors = errors(doc(items = listOf(ItemDoc("potion", "Potion", "Red.", "hall", ItemUseDoc(ItemUseDoc.Kind.HEAL)))))

            assertThat(errors).containsExactly("item 'potion': use kind 'heal' is missing 'amount' (it needs 'amount')")
        }

        @Test
        fun `set_flag without key and value is reported`() {
            val errors = errors(doc(items = listOf(ItemDoc("rune", "Rune", "Glows.", "hall", ItemUseDoc(ItemUseDoc.Kind.SET_FLAG)))))

            assertThat(errors).containsExactly("item 'rune': use kind 'set_flag' is missing 'key', 'value' (it needs 'key' and 'value')")
        }

        @Test
        fun `fields that belong to another use kind are reported, not silently dropped`() {
            val use = ItemUseDoc(ItemUseDoc.Kind.HEAL, amount = 3, from = "hall", value = "x")

            val errors = errors(doc(items = listOf(ItemDoc("potion", "Potion", "Red.", "hall", use))))

            assertThat(errors).containsExactly("item 'potion': use kind 'heal' does not take 'from', 'value' (it only takes 'amount'); remove them")
        }

        @Test
        fun `every problem is reported at once, not just the first`() {
            val broken = doc(
                locations = doc().locations + LocationDoc("cellar", "Cellar 2", "Again.", emptyList()),
                items = listOf(
                    ItemDoc("key", "Key", "A key.", "attic", ItemUseDoc(ItemUseDoc.Kind.HEAL)),
                    ItemDoc("key", "Key", "A key.", "hall"),
                ),
                npcs = listOf(NpcDoc("guard", "Guard", "roof", "Gruff.", emptyList())),
            )

            assertThat(errors(broken)).containsExactly(
                "duplicate location id 'cellar' (used 2 times); every location id must be unique",
                "duplicate item id 'key' (used 2 times); every item id must be unique",
                "item 'key' is placed in unknown location 'attic'; known locations: hall, cellar",
                "item 'key': use kind 'heal' is missing 'amount' (it needs 'amount')",
                "NPC 'guard' is placed in unknown location 'roof'; known locations: hall, cellar",
            )
        }

        @Test
        fun `a doc without locations says so in the error`() {
            val errors = errors(doc(locations = emptyList(), npcs = emptyList(), items = listOf(ItemDoc("key", "Key", "A key.", "hall"))))

            assertThat(errors).containsExactly("item 'key' is placed in unknown location 'hall'; known locations: (none)")
        }
    }

    @Nested
    inner class ToDoc {
        @Test
        fun `an item that is in no location is a programming error`() {
            val world = TestWorld.world().let { it.replace(it.location(TestWorld.HALL).copy(items = emptySet())) }

            assertThatThrownBy { world.toDoc() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("item 'potion' is not placed in any location")
        }

        @Test
        fun `an item placed in two locations is a programming error`() {
            val world = TestWorld.world().let { it.replace(it.location(TestWorld.VAULT).copy(items = setOf(TestWorld.STONE, TestWorld.KEY))) }

            assertThatThrownBy { world.toDoc() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("item 'key' is placed in 2 locations: cellar, vault")
        }

        @Test
        fun `a location holding an undefined NPC is a programming error`() {
            val world = TestWorld.world().let { it.replace(it.location(TestWorld.HALL).copy(npcs = setOf(NpcId("ghost")))) }

            assertThatThrownBy { world.toDoc() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("NPC 'ghost' is placed in hall but is not defined")
        }

        @Test
        fun `a map key that differs from its value's id is a programming error`() {
            val world = TestWorld.world().let { it.copy(locations = it.locations + (LocationId("alias") to it.location(TestWorld.HALL))) }

            assertThatThrownBy { world.toDoc() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("location key 'alias' holds location 'hall'")
        }
    }

    @Nested
    inner class JsonCodec {
        @Test
        fun `a doc survives encode then decode`() {
            val doc = SampleWorld.english.toDoc()

            assertThat(AdventureJson.decode(AdventureJson.encode(doc))).isEqualTo(doc)
        }

        @Test
        fun `use kinds are written in snake_case and defaults are left out`() {
            val text = AdventureJson.encode(SampleWorld.english.toDoc())

            assertThat(text).contains("\"kind\": \"unlock_exit\"", "\"kind\": \"heal\"", "\"locked\": true")
            assertThat(text).doesNotContain("\"locked\": false", "UNLOCK_EXIT", "null")
        }

        @Test
        fun `decodes the documented shape, as an LLM would write it`() {
            val text = """
                {
                  "title": "Test", "intro": "Intro", "start": "hall",
                  "goal": {"description": "Bring the key to the hall.", "item": "key", "location": "hall"},
                  "locations": [
                    {"id": "hall", "name": "Hall", "description": "A hall.", "exits": [{"to": "cellar"}]},
                    {"id": "cellar", "name": "Cellar", "description": "A cellar.", "exits": [{"to": "hall", "locked": true}]}
                  ],
                  "items": [
                    {"id": "key", "name": "Key", "description": "A key.", "location": "cellar",
                     "use": {"kind": "unlock_exit", "from": "cellar", "to": "hall"}},
                    {"id": "rune", "name": "Rune", "description": "Glows.", "location": "hall",
                     "use": {"kind": "set_flag", "key": "rune_read", "value": "yes", "amount": null}}
                  ],
                  "npcs": [{"id": "guard", "name": "Guard", "location": "hall", "persona": "Gruff.", "facts": ["Knows things."]}]
                }
            """.trimIndent()

            val world = mapped(AdventureJson.decode(text))

            assertThat(world.location(LocationId("cellar")).exits).containsExactly(Exit(LocationId("hall"), locked = true))
            assertThat(world.items.getValue(ItemId("rune")).use).isEqualTo(ItemUse.SetFlag("rune_read", "yes"))
            assertThat(world.location(LocationId("hall")).npcs).containsExactly(NpcId("guard"))
        }

        @Test
        fun `decoding is strict about unknown keys`() {
            val text = AdventureJson.encode(doc()).replaceFirst("\"title\"", "\"mood\": \"grim\", \"title\"")

            assertThatThrownBy { AdventureJson.decode(text) }.isInstanceOf(SerializationException::class.java)
        }
    }

    private fun mapped(doc: AdventureDoc): World = when (val mapping = doc.toWorld()) {
        is DocMapping.Mapped -> mapping.world
        is DocMapping.Invalid -> throw AssertionError("expected Mapped but got errors: ${mapping.errors}")
    }

    private fun errors(doc: AdventureDoc): List<String> = when (val mapping = doc.toWorld()) {
        is DocMapping.Mapped -> throw AssertionError("expected Invalid but got a world: ${mapping.world}")
        is DocMapping.Invalid -> mapping.errors
    }

    private fun doc(
        start: String = "hall",
        goal: GoalDoc = GoalDoc("Bring the stone to the hall.", item = "stone", location = "hall"),
        locations: List<LocationDoc> = listOf(
            LocationDoc("hall", "Hall", "A hall.", listOf(ExitDoc("cellar"))),
            LocationDoc("cellar", "Cellar", "A cellar.", listOf(ExitDoc("hall", locked = true))),
        ),
        items: List<ItemDoc> = listOf(
            ItemDoc("key", "Key", "A key.", "cellar", ItemUseDoc(ItemUseDoc.Kind.UNLOCK_EXIT, from = "cellar", to = "hall")),
            ItemDoc("potion", "Potion", "Red.", "hall", ItemUseDoc(ItemUseDoc.Kind.HEAL, amount = 4)),
            ItemDoc("stone", "Stone", "Precious.", "cellar"),
        ),
        npcs: List<NpcDoc> = listOf(NpcDoc("guard", "Guard", "hall", "Gruff.", listOf("Knows things."))),
    ) = AdventureDoc("Test", "Intro", start, goal, locations, items, npcs)
}
