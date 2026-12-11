// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import com.zangetsu101.pass.passstore.EntryPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource

class NewEntryPathTest {
    @Test
    fun `entry paths allow spaces and dots inside names`() {
        val path = EntryPath("  github.com/my bank  ")
        assertEquals("github.com/my bank", path.value)
        assertNull(path.error)
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @MethodSource("invalidPaths")
    fun `an invalid entry path shows its error`(
        path: String,
        error: String,
    ) {
        assertEquals(error, EntryPath(path).error)
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "cards/visa, true",
        "credit-cards/visa, true",
        "finance/cards/visa/daily, true",
        "cards/cards/visa, true",
        "cards, false",
        "credit-cards, false",
        "Cards/visa, false",
        "my-cards/visa, false",
        "dev/github.com/alice, false",
        "card/visa, false",
    )
    fun `a path is in a Card Folder when a folder in it is named cards or credit-cards`(
        path: String,
        inCardFolder: Boolean,
    ) {
        assertEquals(inCardFolder, EntryPath(path).inCardFolder)
    }

    @Test
    fun `grouped store reports folder hints and matches folder prefixes`() {
        val index =
            EntryPathOptions(
                listOf("dev/github.com/alex", "dev/github.com/ann", "work/morgan"),
                setOf("dev", "dev/github.com", "work", "empty"),
            )
        assertEquals("name it like your store · 3 entries", index.hint(EntryPath("")))
        assertEquals("new in dev/github.com/ · 2 entries there", index.hint(EntryPath("dev/github.com/sam")))
        assertEquals("new · creates folder dev/gitlab.com/", index.hint(EntryPath("dev/gitlab.com/sam")))
        assertEquals(listOf("dev/github.com"), index.suggestions(EntryPath("dev/git")).map { it.path })
        assertEquals("new in empty/ · 0 entries there", index.hint(EntryPath("empty/sam")))
        assertEquals(listOf("empty"), index.suggestions(EntryPath("em")).map { it.path })
    }

    @Test
    fun `a folder suggestion highlights only the typed name`() {
        val options = EntryPathOptions(emptyList(), setOf("dev/github.com"))
        val suggestion = options.suggestions(EntryPath("dev/git")).single()

        assertEquals("git", suggestion.path.substring(suggestion.match))
    }

    @Test
    fun `flat store matches entry names by substring`() {
        val index = EntryPathOptions(listOf("github.com", "gitlab.com", "bank"), emptySet())
        assertEquals("new entry · 3 in store", index.hint(EntryPath("mail")))
        assertEquals(listOf("github.com", "gitlab.com"), index.suggestions(EntryPath("IT")).map { it.path })
        assertEquals(emptyList<PathSuggestion>(), index.suggestions(EntryPath("g")))
    }

    companion object {
        @JvmStatic
        fun invalidPaths() =
            listOf(
                Arguments.of("", "enter an entry path"),
                Arguments.of("/email", "path has an empty segment"),
                Arguments.of("email/", "path has an empty segment"),
                Arguments.of("email//gmail", "path has an empty segment"),
                Arguments.of(".", "a path segment cannot start with a dot"),
                Arguments.of("..", "a path segment cannot start with a dot"),
                Arguments.of("email/../gmail", "a path segment cannot start with a dot"),
                Arguments.of(".hidden", "a path segment cannot start with a dot"),
                Arguments.of("email/.hidden", "a path segment cannot start with a dot"),
                Arguments.of("email.gpg", "leave off the .gpg extension"),
                Arguments.of("email\\gmail", "path has an invalid character"),
                Arguments.of("email:gmail", "path has an invalid character"),
                Arguments.of("email*gmail", "path has an invalid character"),
                Arguments.of("email?gmail", "path has an invalid character"),
                Arguments.of("email\"gmail", "path has an invalid character"),
                Arguments.of("email<gmail", "path has an invalid character"),
                Arguments.of("email>gmail", "path has an invalid character"),
                Arguments.of("email|gmail", "path has an invalid character"),
                Arguments.of("email\tgmail", "path has an invalid character"),
                Arguments.of("NUL", "path uses a name reserved by Windows"),
                Arguments.of("work/com1.txt", "path uses a name reserved by Windows"),
                Arguments.of("work/LPT¹", "path uses a name reserved by Windows"),
                Arguments.of("dev./alice", "a folder name cannot end with a space or dot"),
                Arguments.of("dev /alice", "a folder name cannot end with a space or dot"),
            )
    }
}
