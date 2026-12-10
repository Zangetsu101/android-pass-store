// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.platform

import android.app.AlarmManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.browser.ClipboardClearReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidSecretClipboardTest {
    @Test
    fun `copy marks the clip sensitive and replaces the clear alarm`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val adapter = AndroidSecretClipboard(context)

        adapter.copy("password", "first", 30_000L)
        val beforeSecond = System.currentTimeMillis()
        adapter.copy("otp", "287082", 12_000L)
        val afterSecond = System.currentTimeMillis()

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("otp", clip!!.description.label)
        assertEquals("287082", clip.getItemAt(0).text)
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)

        val scheduled = shadowOf(alarmManager).scheduledAlarms
        assertEquals(1, scheduled.size)
        val alarm = scheduled.single()
        assertEquals(ClipboardClearReceiver::class.java.name, shadowOf(alarm.operation).savedIntent.component?.className)
        assertTrue(alarm.triggerAtTime in (beforeSecond + 12_000L)..(afterSecond + 12_000L))
    }
}
