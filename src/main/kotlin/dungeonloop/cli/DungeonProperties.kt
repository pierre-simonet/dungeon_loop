package dungeonloop.cli

import dungeonloop.i18n.Language
import dungeonloop.llm.Effort
import dungeonloop.llm.ThinkingDisplay
import dungeonloop.trace.TraceLevel
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** Everything under `dungeon:` in application.yml. */
@ConfigurationProperties("dungeon")
data class DungeonProperties(
    val models: Models = Models(),
    /** USD per million tokens, keyed by model id. */
    val pricing: Map<String, Price> = emptyMap(),
    val agent: Agent = Agent(),
    val trace: Trace = Trace(),
    val llm: Llm = Llm(),
    val ui: Ui = Ui(),
    val player: Player = Player(),
    val forge: Forge = Forge(),
    val router: Routing = Routing(),
    val lawyer: Lawyer = Lawyer(),
    val engine: Engine = Engine(),
    val sideQuest: SideQuest = SideQuest(),
    val bench: Bench = Bench(),
    /** Fix the dice for reproducible sessions; empty = random. */
    val diceSeed: Long? = null,
    /** What the player reads (story and menus) at startup; `/language` changes it in game. */
    val language: Language = Language.EN,
) {
    data class Models(
        val gameMaster: String = "claude-sonnet-5-5",
        val cheap: String = "claude-haiku-5-5",
        /** The Forge's writer: premise, map, placement and fixer. Critic and personas use [cheap]. */
        val forge: String = "claude-sonnet-5-5",
    )

    /** [cacheRead] / [cacheWrite] (yml: `cache-read` / `cache-write`): null = derived from [input]. */
    data class Price(
        val input: Double = 0.0,
        val output: Double = 0.0,
        val cacheRead: Double? = null,
        val cacheWrite: Double? = null,
    )

    data class Agent(
        val maxIterations: Int = 8,
        val maxTokens: Int = 16_000,
        val sessionTokenBudget: Long = 500_000,
        val effort: Effort = Effort.MEDIUM,
        val thinkingDisplay: ThinkingDisplay = ThinkingDisplay.SUMMARIZED,
    )

    data class Trace(val level: TraceLevel = TraceLevel.SUMMARY, val dir: String = "traces")

    /** [timeout] null = the SDK default (it scales with max_tokens). */
    data class Llm(val promptCaching: Boolean = true, val timeout: Duration? = null, val maxRetries: Int = 2)

    data class Ui(val ansi: AnsiMode = AnsiMode.AUTO)

    data class Player(val maxHp: Int = 20)

    /** The Adventure Forge (Phase 2 workflow). */
    data class Forge(
        val maxRetries: Int = 2,
        val maxFixRounds: Int = 2,
        val passScore: Double = 7.0,
        val maxTokens: Int = 16_000,
        val effort: Effort = Effort.LOW,
        val thinkingDisplay: ThinkingDisplay = ThinkingDisplay.SUMMARIZED,
        val dir: String = "adventures",
    )

    /** Phase 3: a cheap classifier in front of the engine (model: [Models.cheap]). */
    data class Routing(val enabled: Boolean = true)

    /** Phase 3: the rules lawyer checks each turn's narration (model: [Models.cheap]). Toggle with /lawyer. */
    data class Lawyer(val enabled: Boolean = true)

    /** Phase 3: which Game Master plays ("agent" or "workflow", switch with /engine), and the workflow GM's settings. */
    data class Engine(
        val default: String = "agent",
        val workflowEffort: Effort = Effort.LOW,
        val workflowMaxTokens: Int = 16_000,
        val historyTurns: Int = 3,
    )

    /** Phase 3: the GM's spawn_side_quest tool (model: [Models.forge]); 0 disables the tool. */
    data class SideQuest(val maxPerSession: Int = 2)

    /** Phase 3: --bench scenarios/<file>.txt replays a scenario against both engines with this dice seed. */
    data class Bench(val scenario: String? = null, val seed: Long = 42)

    enum class AnsiMode { AUTO, FORCE, NONE }
}
