package dungeonloop

import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import kotlin.system.exitProcess

@SpringBootApplication
@ConfigurationPropertiesScan
class DungeonLoopApplication

fun main(args: Array<String>) {
    // The REPL (or the bench) runs inside startup (ApplicationRunner). When it returns, close the
    // context (releasing the HTTP client and the trace file) and exit.
    exitProcess(SpringApplication.exit(runApplication<DungeonLoopApplication>(*benchArgs(args))))
}

/**
 * `--bench scenarios/x.txt` (or `--bench=scenarios/x.txt`) runs the bench instead of the REPL:
 * translated into `--dungeon.bench.scenario=...` and `--dungeon.repl.enabled=false`.
 */
fun benchArgs(args: Array<String>): Array<String> {
    val flag = args.indexOf("--bench")
    val file = when {
        flag >= 0 -> args.getOrNull(flag + 1)?.takeUnless { it.startsWith("--") } ?: return args
        else -> args.firstOrNull { it.startsWith("--bench=") }?.substringAfter('=') ?: return args
    }
    val rest = args.filterIndexed { i, arg -> i != flag && (flag < 0 || i != flag + 1) && !arg.startsWith("--bench=") }
    return (rest + "--dungeon.bench.scenario=$file" + "--dungeon.repl.enabled=false").toTypedArray()
}
