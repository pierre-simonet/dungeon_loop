package dungeonloop.trace

private val CONTROL_CHARS = Regex("[\\x00-\\x08\\x0B-\\x1F\\x7F\\x80-\\x9F]")

/**
 * Model output is untrusted: strip control characters (ESC sequences could recolour or rewrite
 * the terminal). Newlines and tabs are kept.
 */
fun String.safeForTerminal(): String = replace(CONTROL_CHARS, "")

fun String.truncate(max: Int): String = if (length <= max) this else take(max) + "... (+${length - max} chars)"
