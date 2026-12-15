// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.zangetsu101.pass.passstore.PassEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TreeViewTest {
    private fun entry(path: String) =
        PassEntry(
            path = "$path.gpg",
            domain = path.substringBeforeLast('/').substringAfterLast('/'),
            username = path.substringAfterLast('/'),
            encryptedFile = File("$path.gpg"),
        )

    private val others = (1..30).map { entry("folder$it/site$it.com/user$it") }
    private val target = entry("work/aws.amazon.com/alex.morgan")

    @Test
    fun `shows the first entry at the top when an Entry Search changes only the order of the entries`() =
        runComposeUiTest {
            var entries by mutableStateOf(others + target)
            setContent {
                TreeView(
                    entries = entries,
                    selectedPath = null,
                    collapsedDirs = emptySet(),
                    onToggleDir = {},
                    onEntryClick = {},
                )
            }
            onNodeWithText("work/aws.amazon.com/").assertDoesNotExist()

            val bestMatchFirst = listOf(target) + others
            entries = bestMatchFirst

            onNodeWithText("work/aws.amazon.com/").assertTopPositionInRootIsEqualTo(0.dp)
            onNodeWithText("alex.morgan").assertIsDisplayed()
        }

    @Test
    fun `scrolls to the selected entry`() =
        runComposeUiTest {
            setContent {
                TreeView(
                    entries = others + target,
                    selectedPath = "work/aws.amazon.com/alex.morgan.gpg",
                    collapsedDirs = emptySet(),
                    onToggleDir = {},
                    onEntryClick = {},
                )
            }

            onNodeWithText("alex.morgan").assertIsDisplayed()
        }

    @Test
    fun `a collapsed folder shows its count and hides its entries`() =
        runComposeUiTest {
            val toggled = mutableListOf<String>()
            setContent {
                TreeView(
                    entries = listOf(entry("dev/github.com/alice"), entry("dev/github.com/bob"), entry("dev/gitlab.com/carol")),
                    selectedPath = null,
                    collapsedDirs = setOf("dev/github.com"),
                    onToggleDir = { toggled += it },
                    onEntryClick = {},
                )
            }

            onNodeWithText("alice").assertDoesNotExist()
            onNodeWithText("bob").assertDoesNotExist()
            onNodeWithText("2").assertIsDisplayed()
            onNodeWithText("carol").assertIsDisplayed()

            onNodeWithText("dev/github.com/").performClick()

            assertEquals(listOf("dev/github.com"), toggled)
        }

    @Test
    fun `an entry at the store root shows with no folder header`() =
        runComposeUiTest {
            setContent {
                TreeView(
                    entries = listOf(entry("github.com")),
                    selectedPath = null,
                    collapsedDirs = emptySet(),
                    onToggleDir = {},
                    onEntryClick = {},
                )
            }

            onNodeWithText("github.com").assertTopPositionInRootIsEqualTo(0.dp)
            onNodeWithText("/", substring = true).assertDoesNotExist()
        }
}
