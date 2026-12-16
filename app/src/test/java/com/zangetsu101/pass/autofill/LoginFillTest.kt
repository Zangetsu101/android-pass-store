// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35])
class LoginFillTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val usernameId = View(context).autofillId
    private val passwordId = View(context).autofillId

    @Test
    fun `login fill writes the username line and not the file name`() {
        val fill = loginFill(decrypted("s3cr3t\nurl: https://github.com\nlogin: dave", fileUsername = "github.com"), usernameId, passwordId)

        assertEquals(
            listOf(usernameId to "dave", passwordId to "s3cr3t"),
            fill.map { (id, value) -> id to value.textValue.toString() },
        )
    }

    @Test
    fun `login fill skips a field that the form does not have`() {
        assertEquals(listOf(passwordId), loginFill(decrypted("s3cr3t", fileUsername = "alice"), null, passwordId).map { it.first })
    }

    @Test
    fun `login fill writes the file name when the entry has no username line`() {
        val fill = loginFill(decrypted("s3cr3t\n", fileUsername = "alice"), usernameId, null)

        assertEquals(listOf(usernameId to "alice"), fill.map { (id, value) -> id to value.textValue.toString() })
    }

    private fun decrypted(
        plaintext: String,
        fileUsername: String,
    ) = DecryptedEntry(
        PassEntry("web/$fileUsername.gpg", "web", fileUsername, File("web/$fileUsername.gpg")),
        EntryText.read(plaintext),
        byteArrayOf(),
    )
}
