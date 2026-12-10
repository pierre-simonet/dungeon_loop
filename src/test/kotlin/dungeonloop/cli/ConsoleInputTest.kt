package dungeonloop.cli

import com.github.ajalt.mordant.terminal.TerminalRecorder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.nio.charset.Charset

class ConsoleInputTest {

    private fun input(bytes: ByteArray, charset: Charset) = ConsoleInput(ByteArrayInputStream(bytes), charset)

    @Test
    fun `lines are decoded in the console's own encoding, accents included`() {
        val cp850 = Charset.forName("IBM850") // the usual Windows console code page in France
        val console = input("Je vais à l'église\nOù est la clé ?\n".toByteArray(cp850), cp850)

        assertThat(console.readLine()).isEqualTo("Je vais à l'église")
        assertThat(console.readLine()).isEqualTo("Où est la clé ?")
        assertThat(console.readLine()).isNull()
    }

    @Test
    fun `a byte that does not decode becomes a replacement character instead of ending the session`() {
        val console = input(byteArrayOf('J'.code.toByte(), 0xE9.toByte(), '\n'.code.toByte(), 'o'.code.toByte(), 'k'.code.toByte()), Charsets.UTF_8)

        assertThat(console.readLine()).isEqualTo("J�")
        assertThat(console.readLine()).isEqualTo("ok")
        assertThat(console.readLine()).isNull()
    }

    @Test
    fun `the wrapped terminal interface reads its lines from the console input`() {
        val wrapped = TerminalRecorder().readingFrom(input("à vous\n".toByteArray(Charsets.UTF_8), Charsets.UTF_8))

        assertThat(wrapped.readLineOrNull(hideInput = false)).isEqualTo("à vous")
        assertThat(wrapped.readLineOrNull(hideInput = false)).isNull()
    }
}
