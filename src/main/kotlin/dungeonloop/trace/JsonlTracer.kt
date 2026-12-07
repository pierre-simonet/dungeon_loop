package dungeonloop.trace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Appends one JSON object per event to a file, for analysis after the session. */
class JsonlTracer(val path: Path, private val clock: Clock = Clock.systemDefaultZone()) : Tracer, AutoCloseable {
    private val json = Json { encodeDefaults = true }
    private val writer: BufferedWriter

    init {
        path.parent?.let { Files.createDirectories(it) }
        writer = Files.newBufferedWriter(path)
    }

    @Synchronized
    override fun record(event: TraceEvent) {
        val fields = json.encodeToJsonElement(TraceEvent.serializer(), event).jsonObject
        val line = JsonObject(mapOf("ts" to JsonPrimitive(clock.instant().toString())) + fields)
        writer.write(line.toString())
        writer.newLine()
        writer.flush()
    }

    @Synchronized
    override fun close() = writer.close()

    companion object {
        private val FILE_NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        fun newSession(directory: Path, clock: Clock = Clock.systemDefaultZone()): JsonlTracer =
            JsonlTracer(directory.resolve("${LocalDateTime.now(clock).format(FILE_NAME)}.jsonl"), clock)
    }
}
