package dungeonloop.cli

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ApiKeyTest {

    @TempDir
    lateinit var dir: Path

    private val noEnv: (String) -> String? = { null }

    private fun dotEnv(content: String): Path = dir.resolve(".env").also { Files.writeString(it, content) }

    @Test
    fun `the environment variable wins over the dotenv file`() {
        val file = dotEnv("ANTHROPIC_API_KEY=from-file\n")
        val key = resolveApiKey(env = { if (it == "ANTHROPIC_API_KEY") "from-env" else null }, dotEnvFile = file)
        assertThat(key).isEqualTo("from-env")
    }

    @Test
    fun `a blank environment variable falls back to the dotenv file`() {
        val file = dotEnv("ANTHROPIC_API_KEY=from-file\n")
        assertThat(resolveApiKey(env = { "  " }, dotEnvFile = file)).isEqualTo("from-file")
    }

    @Test
    fun `no variable and no file means no key`() {
        assertThat(resolveApiKey(env = noEnv, dotEnvFile = dir.resolve(".env"))).isNull()
    }

    @Test
    fun `an empty value in the file means no key`() {
        val file = dotEnv("# fill me in\nANTHROPIC_API_KEY=\n")
        assertThat(resolveApiKey(env = noEnv, dotEnvFile = file)).isNull()
    }

    @Test
    fun `reads comments, blank lines, export prefix, quotes and CRLF`() {
        val file = dotEnv("# comment\r\n\r\nexport OTHER = 'x y'\r\nANTHROPIC_API_KEY=\"sk-test\"\r\n")
        assertThat(readDotEnv(file)).isEqualTo(mapOf("OTHER" to "x y", "ANTHROPIC_API_KEY" to "sk-test"))
    }

    @Test
    fun `ignores lines without a key`() {
        val file = dotEnv("garbage\n=value\nANTHROPIC_API_KEY=sk-test\n")
        assertThat(readDotEnv(file)).isEqualTo(mapOf("ANTHROPIC_API_KEY" to "sk-test"))
    }

    @Test
    fun `reads a UTF-8 file with a BOM`() {
        val file = dir.resolve(".env").also { Files.write(it, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "ANTHROPIC_API_KEY=sk-test\n".toByteArray()) }
        assertThat(resolveApiKey(env = noEnv, dotEnvFile = file)).isEqualTo("sk-test")
    }

    @Test
    fun `reads a UTF-16 file, as Windows PowerShell 5 writes it with echo and a redirection`() {
        val file = dir.resolve(".env").also { Files.write(it, "﻿ANTHROPIC_API_KEY=sk-test\r\n".toByteArray(Charsets.UTF_16LE)) }
        assertThat(resolveApiKey(env = noEnv, dotEnvFile = file)).isEqualTo("sk-test")
    }
}
