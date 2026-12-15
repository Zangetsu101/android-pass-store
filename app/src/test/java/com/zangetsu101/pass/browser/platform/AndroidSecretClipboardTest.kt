// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import android.app.AlarmManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.browser.ClipboardClearReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class AndroidSecretClipboardTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val adapter = AndroidSecretClipboard(context)

    private fun fireAlarm() {
        shadowOf(alarmManager)
            .scheduledAlarms
            .single()
            .operation!!
            .send()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(sdk = [35])
    fun `copy marks the clip sensitive and replaces the clear alarm`() {
        adapter.copy("password", "first", 30_000L)
        val beforeSecond = System.currentTimeMillis()
        adapter.copy("otp", "287082", 12_000L)
        val afterSecond = System.currentTimeMillis()

        val clip = clipboard.primaryClip!!
        assertEquals("otp", clip.description.label)
        assertEquals("287082", clip.getItemAt(0).text)
        assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

        val alarm = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(ClipboardClearReceiver::class.java.name, shadowOf(alarm.operation).savedIntent.component?.className)
        assertTrue(alarm.triggerAtTime in (beforeSecond + 12_000L)..(afterSecond + 12_000L))
    }

    @Test
    @Config(sdk = [30])
    fun `below Android 13 the clip has no sensitive flag`() {
        adapter.copy("password", "s3cr3t", 30_000L)

        val clip = clipboard.primaryClip!!
        assertEquals("s3cr3t", clip.getItemAt(0).text)
        assertNull(clip.description.extras)
    }

    @Test
    @Config(sdk = [35])
    fun `the alarm clears the clipboard`() {
        adapter.copy("password", "s3cr3t", 30_000L)

        fireAlarm()

        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    @Config(sdk = [27])
    fun `below Android 9 the alarm replaces the secret with an empty clip`() {
        adapter.copy("password", "s3cr3t", 30_000L)

        fireAlarm()

        val clip = clipboard.primaryClip!!
        assertEquals("", clip.getItemAt(0).text)
        assertEquals("", clip.description.label)
    }
}
