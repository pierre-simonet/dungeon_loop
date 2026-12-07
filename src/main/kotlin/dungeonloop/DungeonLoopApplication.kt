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
    // The REPL runs inside startup (ApplicationRunner). When it returns, close the context
    // (releasing the HTTP client and the trace file) and exit.
    exitProcess(SpringApplication.exit(runApplication<DungeonLoopApplication>(*args)))
}
