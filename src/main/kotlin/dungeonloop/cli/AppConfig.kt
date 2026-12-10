package dungeonloop.cli

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.github.ajalt.mordant.rendering.AnsiLevel
import com.github.ajalt.mordant.terminal.Terminal
import dungeonloop.llm.AnthropicLlmClient
import dungeonloop.trace.FanOutTracer
import dungeonloop.trace.JsonlTracer
import dungeonloop.trace.ModelPrice
import dungeonloop.trace.PriceTable
import dungeonloop.trace.TerminalTracer
import dungeonloop.trace.Tracer
import dungeonloop.trace.TracingLlmClient
import dungeonloop.trace.UsageMeter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import java.nio.file.Path

private const val NON_INTERACTIVE_WIDTH = 140

/** Wiring only: plain constructors, no magic. */
@Configuration
class AppConfig {

    /**
     * When stdout is not a TTY (Gradle, pipes), Mordant would wrap at 79 columns: use a wider default.
     * Mordant's own interface (size and ANSI detection), with the player's lines read in the console's encoding.
     */
    @Bean
    fun terminal(props: DungeonProperties): Terminal {
        val io = Terminal().terminalInterface.readingFrom(ConsoleInput(System.`in`, ConsoleInput.stdinCharset()))
        return when (props.ui.ansi) {
            DungeonProperties.AnsiMode.AUTO -> Terminal(nonInteractiveWidth = NON_INTERACTIVE_WIDTH, terminalInterface = io)
            DungeonProperties.AnsiMode.FORCE ->
                Terminal(ansiLevel = AnsiLevel.TRUECOLOR, nonInteractiveWidth = NON_INTERACTIVE_WIDTH, terminalInterface = io)
            DungeonProperties.AnsiMode.NONE ->
                Terminal(ansiLevel = AnsiLevel.NONE, nonInteractiveWidth = NON_INTERACTIVE_WIDTH, terminalInterface = io)
        }
    }

    @Bean
    fun usageMeter() = UsageMeter()

    @Bean
    fun terminalTracer(terminal: Terminal, meter: UsageMeter, props: DungeonProperties) =
        TerminalTracer(terminal, meter, props.trace.level)

    @Bean(destroyMethod = "close")
    fun jsonlTracer(props: DungeonProperties): JsonlTracer = JsonlTracer.newSession(Path.of(props.trace.dir))

    /** The tracer everyone uses. The meter goes first so running totals are up to date when printed. */
    @Bean
    @Primary
    fun tracer(meter: UsageMeter, terminalTracer: TerminalTracer, jsonlTracer: JsonlTracer): Tracer =
        FanOutTracer(listOf(meter, terminalTracer, jsonlTracer))

    /** The SDK adapter. The key comes from the environment variable or `.env` (see [resolveApiKey]), never logged. */
    @Bean(destroyMethod = "close")
    fun anthropicLlmClient(props: DungeonProperties): AnthropicLlmClient {
        val apiKey = resolveApiKey()
        val client = apiKey?.let {
            val builder = AnthropicOkHttpClient.builder().apiKey(it).maxRetries(props.llm.maxRetries)
            // No explicit timeout = the SDK's default, which scales with max_tokens.
            props.llm.timeout?.let(builder::timeout)
            builder.build()
        }
        return AnthropicLlmClient(client, props.llm.promptCaching)
    }

    /** The only LlmClient the app uses: every call goes through the trace. */
    @Bean
    @Primary
    fun llmClient(anthropic: AnthropicLlmClient, tracer: Tracer, props: DungeonProperties) =
        TracingLlmClient(anthropic, tracer, props.priceTable())
}

/** Prices from `dungeon.pricing` (also used by the bench, which traces each engine separately). */
fun DungeonProperties.priceTable() = PriceTable(
    pricing.mapValues { (_, p) ->
        ModelPrice(
            inputPerMTok = p.input,
            outputPerMTok = p.output,
            cacheReadPerMTok = p.cacheRead,
            cacheWritePerMTok = p.cacheWrite,
        )
    },
)
