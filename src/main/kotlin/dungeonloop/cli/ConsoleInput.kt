package dungeonloop.cli

import com.github.ajalt.mordant.terminal.TerminalInterface
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * The lines the player types, decoded in the console's own encoding instead of Kotlin's fixed UTF-8:
 * on Windows a console usually sends Cp850 or Cp1252 bytes, unless `chcp 65001` switched it to UTF-8.
 * A byte that does not decode becomes U+FFFD; Kotlin's reader throws instead, which ended the session
 * at the first accent typed in a non-UTF-8 console.
 */
class ConsoleInput(input: InputStream, charset: Charset) {
    private val reader = BufferedReader(
        InputStreamReader(
            input,
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE),
        ),
    )

    fun readLine(): String? = reader.readLine()

    companion object {
        /** The JDK's `stdin.encoding` (the console's code page, or the platform's for a pipe); UTF-8 if unknown. */
        fun stdinCharset(): Charset =
            System.getProperty("stdin.encoding")?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    }
}

/** This terminal interface, with its lines read from [input] (the game never reads hidden input). */
fun TerminalInterface.readingFrom(input: ConsoleInput): TerminalInterface = object : TerminalInterface by this {
    override fun readLineOrNull(hideInput: Boolean): String? = input.readLine()
}
