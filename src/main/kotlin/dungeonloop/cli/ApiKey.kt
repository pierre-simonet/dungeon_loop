package dungeonloop.cli

import java.nio.file.Files
import java.nio.file.Path

const val API_KEY_VARIABLE = "ANTHROPIC_API_KEY"

/** Looked up in the working directory: the project root with `bootRun`, or wherever `java -jar` is started. */
val DOT_ENV_FILE: Path = Path.of(".env")

/**
 * The Anthropic API key: the ANTHROPIC_API_KEY environment variable when set, otherwise the same entry
 * in the `.env` file (git-ignored). Read directly, not through Spring's Environment, so the key cannot
 * come from application.yml or command-line args. Never logged.
 */
fun resolveApiKey(env: (String) -> String? = System::getenv, dotEnvFile: Path = DOT_ENV_FILE): String? =
    env(API_KEY_VARIABLE)?.trim()?.takeIf { it.isNotEmpty() }
        ?: readDotEnv(dotEnvFile)[API_KEY_VARIABLE]?.takeIf { it.isNotEmpty() }

/**
 * Minimal `.env` reader: one `KEY=value` per line, `#` comments, optional `export ` prefix and quotes.
 * A missing file is empty. Malformed lines are skipped without being echoed (they may hold a secret).
 */
fun readDotEnv(file: Path): Map<String, String> {
    if (!Files.isRegularFile(file)) return emptyMap()
    return decode(Files.readAllBytes(file)).lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { it.removePrefix("export ").trim() }
        .mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq <= 0) null else line.substring(0, eq).trim() to unquote(line.substring(eq + 1).trim())
        }
        .toMap()
}

/** UTF-8 (BOM or not), or UTF-16 with a BOM: what Windows PowerShell 5 writes with `echo ... > .env`. */
private fun decode(bytes: ByteArray): String {
    val utf16 = bytes.size >= 2 &&
        ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
    return if (utf16) String(bytes, Charsets.UTF_16) else String(bytes, Charsets.UTF_8).removePrefix("﻿")
}

private fun unquote(value: String): String =
    if (value.length >= 2 && value.first() == value.last() && value.first() in "\"'") value.substring(1, value.length - 1) else value
