package dungeonloop.adventure

import dungeonloop.cli.SampleWorld
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class AdventureRepositoryTest {

    @TempDir
    lateinit var tmp: Path

    private val doc = SampleWorld.english.toDoc()
    private val dir: Path get() = tmp.resolve("adventures")
    private val repository: AdventureRepository get() = AdventureRepository(dir)

    @Nested
    inner class Slugify {
        @Test
        fun `lowercases and turns every run of other characters into one dash`() {
            assertThat(slugify("Haunted Lighthouse!")).isEqualTo("haunted-lighthouse")
            assertThat(slugify("  --The   Moonstone__of  Brackenford--  ")).isEqualTo("the-moonstone-of-brackenford")
            assertThat(slugify("Room 101")).isEqualTo("room-101")
        }

        @Test
        fun `drops accents but keeps their letters`() {
            assertThat(slugify("Le Phare Hanté de Château-Noir")).isEqualTo("le-phare-hante-de-chateau-noir")
        }

        @Test
        fun `falls back to adventure when nothing is left`() {
            assertThat(slugify("")).isEqualTo("adventure")
            assertThat(slugify("!!! ???")).isEqualTo("adventure")
            assertThat(slugify("日本語")).isEqualTo("adventure")
        }

        @Test
        fun `is capped at 60 characters, without a trailing dash`() {
            assertThat(slugify("a".repeat(100))).hasSize(60)
            assertThat(slugify("a".repeat(59) + " bcd")).isEqualTo("a".repeat(59))
        }
    }

    @Nested
    inner class SaveAndLoad {
        @Test
        fun `saves pretty JSON under the slug of the hint and loads it back`() {
            val slug = repository.save("Haunted Lighthouse!", doc)

            assertThat(slug).isEqualTo("haunted-lighthouse")
            assertThat(dir.resolve("haunted-lighthouse.json").readText()).startsWith("{\n").contains("\n    \"title\": ")
            assertThat(repository.load(slug)).isEqualTo(LoadResult.Loaded(doc))
        }

        @Test
        fun `a document keeps its language, and files written before languages existed have none`() {
            val slug = repository.save("phare", doc.copy(language = "fr"))
            assertThat(dir.resolve("$slug.json").readText()).contains("\"language\": \"fr\"")
            assertThat((repository.load(slug) as LoadResult.Loaded).doc.language).isEqualTo("fr")

            val old = repository.save("old", doc)
            assertThat(dir.resolve("$old.json").readText()).doesNotContain("language")
            assertThat((repository.load(old) as LoadResult.Loaded).doc.language).isNull()
        }

        @Test
        fun `creates the directory if needed and leaves no temp file behind`() {
            val nested = tmp.resolve("a").resolve("b")

            AdventureRepository(nested).save("x", doc)

            assertThat(nested.listDirectoryEntries().map { it.name }).containsExactly("x.json")
        }

        @Test
        fun `a clashing slug gets a numbered suffix and never overwrites`() {
            val other = doc.copy(title = "Another one")

            val slugs = listOf(repository.save("Crypt", doc), repository.save("crypt", other), repository.save("CRYPT!", doc))

            assertThat(slugs).containsExactly("crypt", "crypt-2", "crypt-3")
            assertThat(repository.load("crypt")).isEqualTo(LoadResult.Loaded(doc))
            assertThat(repository.load("crypt-2")).isEqualTo(LoadResult.Loaded(other))
        }

        @Test
        fun `a suffixed slug still fits in 60 characters and loads`() {
            val hint = "the very long and winding name of an adventure that never ends"

            val first = repository.save(hint, doc)
            val second = repository.save(hint, doc)

            assertThat(first).hasSize(60)
            assertThat(second).hasSizeLessThanOrEqualTo(60).endsWith("-2").doesNotContain("--")
            assertThat(repository.load(second)).isEqualTo(LoadResult.Loaded(doc))
        }

        @Test
        fun `a file of exactly the size limit is still loaded`() {
            val text = AdventureJson.encode(doc)
            dir.createDirectories()
            dir.resolve("big.json").writeText(text + " ".repeat(AdventureRepository.MAX_FILE_BYTES - text.toByteArray().size))

            assertThat(repository.load("big")).isEqualTo(LoadResult.Loaded(doc))
        }
    }

    @Nested
    inner class LoadRefusals {
        @ParameterizedTest
        @ValueSource(strings = ["../x", "a/b", "..", ".", "UPPER", "x\\y", "", "x.json", "-x", "x-", "abc\n", "c:x", "a b"])
        fun `refuses a slug that is not a plain slug`(slug: String) {
            assertThat(repository.load(slug)).isEqualTo(LoadResult.InvalidSlug(slug))
        }

        @Test
        fun `refuses a slug longer than 60 characters`() {
            val slug = "a".repeat(61)

            assertThat(repository.load(slug)).isEqualTo(LoadResult.InvalidSlug(slug))
        }

        @Test
        fun `refuses an absolute path, even one that points at a real adventure`() {
            repository.save("x", doc)
            val absolute = dir.resolve("x").toAbsolutePath().toString()

            assertThat(repository.load(absolute)).isEqualTo(LoadResult.InvalidSlug(absolute))
        }

        @Test
        fun `refuses a traversal even when the target file exists`() {
            tmp.resolve("x.json").writeText(AdventureJson.encode(doc))
            dir.createDirectories()

            assertThat(repository.load("../x")).isEqualTo(LoadResult.InvalidSlug("../x"))
        }

        @Test
        fun `a missing adventure is NotFound`() {
            repository.save("present", doc)

            assertThat(repository.load("absent")).isEqualTo(LoadResult.NotFound("absent"))
        }

        @Test
        fun `a missing directory is NotFound`() {
            assertThat(repository.load("anything")).isEqualTo(LoadResult.NotFound("anything"))
        }

        @Test
        fun `invalid JSON is Corrupt, with a reason that does not echo the file`() {
            write("broken.json", "{ \"title\": \"secret-sauce\", oops")

            val result = repository.load("broken")

            assertThat(result).isInstanceOf(LoadResult.Corrupt::class.java)
            assertThat((result as LoadResult.Corrupt).slug).isEqualTo("broken")
            assertThat(result.reason).doesNotContain("secret-sauce").hasSizeLessThan(80)
        }

        @Test
        fun `unknown keys are Corrupt, with a reason that does not echo them`() {
            write("extra.json", AdventureJson.encode(doc).replaceFirst("\"title\"", "\"secret_key\": \"secret-sauce\", \"title\""))

            val result = repository.load("extra")

            assertThat(result).isInstanceOf(LoadResult.Corrupt::class.java)
            assertThat((result as LoadResult.Corrupt).reason).doesNotContain("secret").hasSizeLessThan(80)
        }

        @Test
        fun `a document with missing fields or wrong types is Corrupt`() {
            write("missing.json", """{"title": "t"}""")
            write("typed.json", AdventureJson.encode(doc).replaceFirst("\"locked\": true", "\"locked\": \"yes\""))

            assertThat(repository.load("missing")).isInstanceOf(LoadResult.Corrupt::class.java)
            assertThat(repository.load("typed")).isInstanceOf(LoadResult.Corrupt::class.java)
        }

        @Test
        fun `an oversized file is Corrupt, refused on its size`() {
            val text = AdventureJson.encode(doc)
            write("huge.json", text + " ".repeat(AdventureRepository.MAX_FILE_BYTES - text.toByteArray().size + 1))

            val result = repository.load("huge")

            assertThat(result).isInstanceOf(LoadResult.Corrupt::class.java)
            assertThat((result as LoadResult.Corrupt).reason).contains("512 KB")
        }

        @Test
        fun `bytes that are not UTF-8 are Corrupt`() {
            dir.createDirectories()
            dir.resolve("binary.json").writeBytes(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D))

            assertThat(repository.load("binary")).isInstanceOf(LoadResult.Corrupt::class.java)
        }

        @Test
        fun `a directory named like an adventure is Corrupt`() {
            dir.resolve("folder.json").createDirectories()

            assertThat(repository.load("folder")).isInstanceOf(LoadResult.Corrupt::class.java)
        }

        @Test
        fun `a symbolic link is refused`() {
            val target = tmp.resolve("outside.json").also { it.writeText(AdventureJson.encode(doc)) }
            dir.createDirectories()
            val linked = try {
                Files.createSymbolicLink(dir.resolve("linked.json"), target)
                true
            } catch (e: IOException) {
                false
            } catch (e: UnsupportedOperationException) {
                false
            }
            assumeTrue(linked, "this OS user may not create symbolic links (Windows without Developer Mode)")

            assertThat(repository.load("linked")).isInstanceOf(LoadResult.Corrupt::class.java)
            assertThat(repository.list()).doesNotContain("linked")
        }
    }

    @Nested
    inner class Listing {
        @Test
        fun `lists the slugs of adventure files, sorted`() {
            repository.save("Zebra Hunt", doc)
            repository.save("Apple Orchard", doc)

            assertThat(repository.list()).containsExactly("apple-orchard", "zebra-hunt")
        }

        @Test
        fun `ignores other files, directories and names that are not slugs`() {
            repository.save("good", doc)
            listOf("notes.txt", "Bad Name.json", "UPPER.json", ".hidden.json", "-dash.json", "x.json.tmp", "y.JSON")
                .forEach { write(it, "{}") }
            dir.resolve("folder.json").createDirectories()

            assertThat(repository.list()).containsExactly("good")
        }

        @Test
        fun `is empty when the directory does not exist`() {
            assertThat(repository.list()).isEmpty()
            assertThat(dir.exists()).isFalse()
        }
    }

    private fun write(name: String, text: String) {
        dir.createDirectories()
        dir.resolve(name).writeText(text)
    }
}
