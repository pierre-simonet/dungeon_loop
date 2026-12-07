package dungeonloop

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class DungeonLoopApplication

fun main(args: Array<String>) {
    runApplication<DungeonLoopApplication>(*args)
}
