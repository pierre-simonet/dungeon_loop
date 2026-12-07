package dungeonloop.trace

/** The tracing port. Everything observable in the app flows through here as a [TraceEvent]. */
fun interface Tracer {
    fun record(event: TraceEvent)

    companion object {
        val NONE = Tracer { }
    }
}

/** Sends each event to several tracers, in order (put the UsageMeter first so totals are up to date). */
class FanOutTracer(private val tracers: List<Tracer>) : Tracer {
    override fun record(event: TraceEvent) = tracers.forEach { it.record(event) }
}
