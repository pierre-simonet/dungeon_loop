package dungeonloop.adventure

import kotlinx.serialization.SerializationException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import kotlin.text.Charsets.UTF_8

/** The outcome of [AdventureRepository.load]. */
sealed interface LoadResult {
    data class Loaded(val doc: AdventureDoc) : LoadResult
    data class NotFound(val slug: String) : LoadResult

    /** The slug is not a plain slug (path separators, dots, upper case, too long...): nothing was read. */
    data class InvalidSlug(val slug: String) : LoadResult

    /** The file exists but cannot be used. [reason] is short and never quotes the file's content. */
    data class Corrupt(val slug: String, val reason: String) : LoadResult
}

/**
 * Adventures stored as `<dir>/<slug>.json`. Slugs reach [load] straight from the player's input,
 * so they are checked against [SLUG] before any path is built, and the file must be a regular file
 * (no symbolic link) of at most [MAX_FILE_BYTES], decoded strictly.
 */
class AdventureRepository(dir: Path) {
    /** Absolute, so the containment check also works when [dir] is relative (e.g. `adventures`). */
    private val root: Path = dir.toAbsolutePath().normalize()

    /**
     * Writes [doc] under a fresh slug made from [nameHint] (`-2`, `-3`... on a clash; an existing file
     * is never overwritten), atomically, creating the directory if needed. Returns the slug.
     *
     * @throws IOException if the file cannot be written.
     */
    fun save(nameHint: String, doc: AdventureDoc): String {
        val text = AdventureJson.encode(doc) + "\n"
        Files.createDirectories(root)
        val (slug, target) = reserve(slugify(nameHint))
        try {
            val temp = Files.createTempFile(root, ".$slug-", ".tmp")
            try {
                Files.writeString(temp, text, UTF_8)
                moveOver(temp, target)
            } finally {
                Files.deleteIfExists(temp)
            }
        } catch (e: IOException) {
            Files.deleteIfExists(target) // release the reserved, still empty, name
            throw e
        }
        return slug
    }

    fun load(slug: String): LoadResult {
        if (!SLUG.matches(slug)) return LoadResult.InvalidSlug(slug)
        val file = root.resolve("$slug.json").normalize()
        if (!file.startsWith(root) || file.parent != root) return LoadResult.InvalidSlug(slug)

        val attributes = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (e: NoSuchFileException) {
            return LoadResult.NotFound(slug)
        } catch (e: IOException) {
            return LoadResult.Corrupt(slug, "the file cannot be read")
        }
        if (attributes.isSymbolicLink) return LoadResult.Corrupt(slug, "symbolic links are refused")
        if (!attributes.isRegularFile) return LoadResult.Corrupt(slug, "not a regular file")
        if (attributes.size() > MAX_FILE_BYTES) return LoadResult.Corrupt(slug, TOO_LARGE)

        val bytes = try {
            // Bounded read: the file may have grown since its size was checked.
            Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(MAX_FILE_BYTES + 1) }
        } catch (e: NoSuchFileException) {
            return LoadResult.NotFound(slug)
        } catch (e: IOException) {
            return LoadResult.Corrupt(slug, "the file cannot be read")
        }
        if (bytes.size > MAX_FILE_BYTES) return LoadResult.Corrupt(slug, TOO_LARGE)

        val text = try {
            UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            return LoadResult.Corrupt(slug, "not valid UTF-8")
        }
        // kotlinx messages quote the input: never pass them on.
        return try {
            LoadResult.Loaded(AdventureJson.decode(text))
        } catch (e: SerializationException) {
            LoadResult.Corrupt(slug, NOT_A_DOC)
        } catch (e: IllegalArgumentException) {
            LoadResult.Corrupt(slug, NOT_A_DOC)
        }
    }

    /** The slugs of the adventure files, sorted. Empty when the directory does not exist. */
    fun list(): List<String> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.newDirectoryStream(root).use { entries ->
            entries
                .filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .map { it.fileName.toString() }
                .filter { it.endsWith(JSON_SUFFIX) }
                .map { it.removeSuffix(JSON_SUFFIX) }
                .filter { SLUG.matches(it) }
                .sorted()
        }
    }

    /** Claims the first free slug by creating its file (atomic: two saves can't pick the same one). */
    private fun reserve(base: String): Pair<String, Path> {
        for (n in 1..MAX_SUFFIX) {
            val slug = if (n == 1) base else withSuffix(base, n)
            val target = root.resolve("$slug$JSON_SUFFIX")
            try {
                Files.createFile(target)
                return slug to target
            } catch (e: FileAlreadyExistsException) {
                continue
            }
        }
        throw IOException("no free slug left for '$base' in $root")
    }

    private fun moveOver(temp: Path, target: Path) {
        try {
            Files.move(temp, target, ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, target, REPLACE_EXISTING)
        }
    }

    companion object {
        /** A slug: lower-case letters, digits and inner dashes, 1 to 60 characters. */
        val SLUG = Regex("^[a-z0-9](?:[a-z0-9-]{0,58}[a-z0-9])?$")
        const val MAX_SLUG_LENGTH = 60
        const val MAX_FILE_BYTES = 512 * 1024

        private const val JSON_SUFFIX = ".json"
        private const val MAX_SUFFIX = 10_000
        private const val TOO_LARGE = "the file is larger than 512 KB"
        private const val NOT_A_DOC = "not a valid adventure JSON document"

        private fun withSuffix(base: String, n: Int): String {
            val suffix = "-$n"
            return base.take(MAX_SLUG_LENGTH - suffix.length).trimEnd('-') + suffix
        }
    }
}

private val COMBINING_MARKS = Regex("\\p{M}+")
private val NOT_SLUG_CHARS = Regex("[^a-z0-9]+")

/**
 * A file-name-safe slug for [text]: lower case, accents dropped (`é` -> `e`), every run of other
 * characters turned into one `-`, no leading or trailing `-`, at most 60 characters; `adventure` when
 * nothing is left. The result always matches [AdventureRepository.SLUG].
 */
fun slugify(text: String): String {
    val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
    return plain
        .replace(NOT_SLUG_CHARS, "-")
        .trim('-')
        .take(AdventureRepository.MAX_SLUG_LENGTH)
        .trimEnd('-')
        .ifEmpty { "adventure" }
}
