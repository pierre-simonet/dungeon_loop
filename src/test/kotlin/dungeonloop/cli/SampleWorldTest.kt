package dungeonloop.cli

import dungeonloop.domain.World
import dungeonloop.domain.validatePlayable
import dungeonloop.i18n.Language
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SampleWorldTest {

    /** The world without its words: ids, exits, locks, placements, item uses, the goal's ids. */
    private fun World.structure() = copy(
        title = "",
        intro = "",
        goal = goal.copy(description = ""),
        locations = locations.mapValues { it.value.copy(name = "", description = "") },
        items = items.mapValues { it.value.copy(name = "", description = "") },
        npcs = npcs.mapValues { it.value.copy(name = "", persona = "", facts = it.value.facts.map { "" }) },
    )

    @Test
    fun `the French Moonstone is the English one with other words`() {
        assertThat(SampleWorld.french.structure()).isEqualTo(SampleWorld.english.structure())
    }

    @Test
    fun `both versions pass every world rule, length limits included`() {
        assertThat(validatePlayable(SampleWorld.english)).isEmpty()
        assertThat(validatePlayable(SampleWorld.french)).isEmpty()
    }

    @Test
    fun `every name the player reads is translated`() {
        val english = SampleWorld.english
        val french = SampleWorld.french
        assertThat(french.title).isEqualTo("La Pierre de Lune de Brackenford")
        assertThat(french.locations.values.map { it.name }).doesNotContainAnyElementsOf(english.locations.values.map { it.name })
        assertThat(french.items.values.map { it.name }).doesNotContainAnyElementsOf(english.items.values.map { it.name })
        assertThat(french.npcs.values.map { it.name }).doesNotContainAnyElementsOf(english.npcs.values.map { it.name })
    }

    @Test
    fun `the language picks the version`() {
        assertThat(SampleWorld.world(Language.EN)).isSameAs(SampleWorld.english)
        assertThat(SampleWorld.world(Language.FR)).isSameAs(SampleWorld.french)
    }
}
