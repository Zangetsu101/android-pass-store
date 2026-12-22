// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File
import java.nio.file.Files

class PassStoreImplTest {
    @TempDir lateinit var root: File

    private val store by lazy { PassStoreImpl({ root }, Dispatchers.IO) }

    private fun addFile(path: String) {
        File(root, path).apply { parentFile?.mkdirs() }.writeText("ciphertext")
    }

    private suspend fun index(vararg paths: String) {
        paths.forEach(::addFile)
        store.buildIndex()
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        nullValues = ["null"],
        value = [
            "web/github.com/alice.gpg,          false, github.com,   alice",
            "github.com.gpg,                    false, null,         github.com",
            "cards/visa/my-card.gpg,            true,  visa,         my-card",
            "cards/my-card.gpg,                 true,  null,         my-card",
            "finance/cards/visa/my-card.gpg,    true,  visa,         my-card",
            "finance/cards/my-card.gpg,         true,  null,         my-card",
            "finance/credit-cards/visa/trip.gpg, true, visa,         trip",
            "finance/cards/personal/visa/a.gpg, true,  visa,         a",
            "cards/personal/credit-cards/a.gpg, true,  credit-cards, a",
            "finance/Cards/visa/my-card.gpg,    false, visa,         my-card",
            "finance/giftcards/visa/my-card.gpg, false, visa,        my-card",
        ],
    )
    fun `the index takes the domain, the username and the Card Entry flag from the path`(
        path: String,
        isCard: Boolean,
        domain: String?,
        username: String,
    ) = runTest {
        addFile(path)

        val entry = store.buildIndex().single()

        assertEquals(PassEntry(path, domain, username, File(root, path), isCard), entry)
    }

    @Test
    fun `the index lists only gpg files and every visible folder`() =
        runTest {
            index("web/github.com/alice.gpg", "README.md", "shared/.gpg-id", ".git/refs/heads/main")

            assertEquals(listOf("web/github.com/alice.gpg"), store.index.value.map { it.path })
            assertEquals(setOf("web", "web/github.com", "shared"), store.folders.value)
        }

    @Test
    fun `an older index build does not replace the result of a newer one`() =
        runTest {
            addFile("old/alice.gpg")
            addFile("new/bob.gpg")
            val roots = mutableListOf(File(root, "old"), File(root, "new"))
            lateinit var store: PassStoreImpl
            var newerBuild: Job? = null
            store =
                PassStoreImpl({
                    val directory = roots.removeFirst()
                    if (newerBuild == null) {
                        newerBuild = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { store.buildIndex() }
                    }
                    directory
                }, Dispatchers.Unconfined)

            store.buildIndex()
            newerBuild?.join()

            assertEquals(listOf("bob.gpg"), store.index.value.map { it.path })
        }

    @Test
    fun `readEntry reads an entry before the index is built`() =
        runTest {
            addFile("cards/visa/personal.gpg")

            val entry = store.readEntry("cards/visa/personal.gpg")

            assertEquals(
                PassEntry("cards/visa/personal.gpg", "visa", "personal", File(root, "cards/visa/personal.gpg"), isCard = true),
                entry,
            )
            assertEquals(emptyList<PassEntry>(), store.index.value)
        }

    @Test
    fun `readEntry finds no entry at a missing path, outside the store or through a symlink`() =
        runTest {
            addFile("web/github.com/alice.gpg")
            File(root, "web/link.com").mkdirs()
            Files.createSymbolicLink(File(root, "web/link.com/alice.gpg").toPath(), File(root, "web/github.com/alice.gpg").toPath())

            assertNull(store.readEntry("web/github.com/missing.gpg"))
            assertNull(store.readEntry("../outside.gpg"))
            assertNull(store.readEntry("web/link.com/alice.gpg"))
        }

    @Test
    fun `resolve returns only the entries of an exact domain match`() =
        runTest {
            index("web/github.com/alice.gpg", "web/gist.github.com/bob.gpg")

            assertEquals(listOf("web/gist.github.com/bob.gpg"), store.resolve("Gist.GitHub.com").map { it.path })
        }

    @Test
    fun `resolve matches a parent domain only at a dot`() =
        runTest {
            index("web/github.com/alice.gpg", "web/hub.com/bob.gpg")

            assertEquals(listOf("web/github.com/alice.gpg"), store.resolve("api.github.com").map { it.path })
            assertEquals(emptyList<String>(), store.resolve("notgithub.com").map { it.path })
        }

    @Test
    fun `resolveByPackage matches the reversed package name with the longest domain first`() =
        runTest {
            index(
                "web/beta.android.github.com/dan.gpg",
                "web/android.github.com/bob.gpg",
                "web/github.com/alice.gpg",
                "com.github.android.beta.gpg",
            )

            assertEquals(
                listOf("web/beta.android.github.com/dan.gpg", "web/android.github.com/bob.gpg", "web/github.com/alice.gpg"),
                store.resolveByPackage("com.github.android.beta").map { it.path },
            )
        }

    @Test
    fun `resolveByPackage matches a domain only with a dot or the end of the name at both sides`() =
        runTest {
            index(
                "web/github.com/alice.gpg",
                "web/github.co/bob.gpg",
                "web/hub.com/carol.gpg",
                "web/android.git/erin.gpg",
                "web/ucb.com/dan.gpg",
            )

            assertEquals(listOf("web/github.com/alice.gpg"), store.resolveByPackage("com.github.android").map { it.path })
            assertEquals(listOf("web/ucb.com/dan.gpg"), store.resolveByPackage("bd.com.ucb.unet").map { it.path })
        }

    @Test
    fun `resolveByPackage skips a folder that is not a whole site domain`() =
        runTest {
            index("otp/github/alice.gpg", "web/hub.com/bob.gpg")

            assertEquals(emptyList<String>(), store.resolveByPackage("com.github.android").map { it.path })
        }

    @Test
    fun `search ranks every entry by exact match, then prefix, then contains, then edit distance`() =
        runTest {
            index(
                "github.gpg",
                "GitHub/personal/alice.gpg",
                "web/mygithub.com/bob.gpg",
                "gibhut.gpg",
                "gitlab.com/carol.gpg",
                "zzzzzzzz/qqqqqqqq.gpg",
            )

            assertEquals(
                listOf(
                    "github.gpg",
                    "GitHub/personal/alice.gpg",
                    "web/mygithub.com/bob.gpg",
                    "gibhut.gpg",
                    "gitlab.com/carol.gpg",
                    "zzzzzzzz/qqqqqqqq.gpg",
                ),
                store.search("GitHub").map { it.path },
            )
        }
}
