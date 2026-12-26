// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.service.autofill.Dataset
import android.view.View
import android.view.autofill.AutofillManager
import androidx.core.content.IntentCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.zangetsu101.pass.decryption.DecryptedEntry
import com.zangetsu101.pass.decryption.Decryption
import com.zangetsu101.pass.passstore.EntryText
import com.zangetsu101.pass.passstore.PassEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35])
class AutofillBaseActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var testScope: TestScope
    private lateinit var tempFile: File
    private lateinit var history: AutofillHistory

    @Before
    fun setup() {
        testScope = TestScope(UnconfinedTestDispatcher())
        tempFile = File.createTempFile("autofill_base_activity_test", ".preferences_pb")
        history = AutofillHistory(PreferenceDataStoreFactory.create(scope = testScope, produceFile = { tempFile }))
        ShadowToast.reset()
    }

    @After
    fun teardown() {
        testScope.cancel()
        tempFile.delete()
    }

    @Test
    fun `an OTP fill returns RESULT_OK with a dataset and records under OTP history`() =
        testScope.runTest {
            val target = FillTarget.Web("github.com")
            val otpEntry = PassEntry("otp/github/alice.gpg", "github", "alice", File("otp/github/alice.gpg"))
            val otherEntry = PassEntry("github.com/bob.gpg", "github.com", "bob", File("github.com/bob.gpg"))
            val form = AutofillForm.Otp(OtpFormFields(listOf(View(context).autofillId)))

            val activity = buildActivity(target, "otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ\n")
            activity.runAuthenticate(otpEntry, form)
            ShadowLooper.idleMainLooper()

            val shadow = shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadow.resultCode)
            assertNotNull(
                IntentCompat.getParcelableExtra(shadow.resultIntent, AutofillManager.EXTRA_AUTHENTICATION_RESULT, Dataset::class.java),
            )
            assertNull(ShadowToast.getTextOfLatestToast())
            assertEquals(
                listOf(otpEntry, otherEntry),
                history.suggestOtp(target, listOf(otherEntry), emptyList(), listOf(otpEntry, otherEntry)),
            )
        }

    @Test
    fun `a card entry filled into a non-card form is not recorded in OTP history`() =
        testScope.runTest {
            val target = FillTarget.Web("github.com")
            val cardEntry = PassEntry("cards/visa/daily.gpg", "visa", "daily", File("cards/visa/daily.gpg"), isCard = true)
            val loginEntry = PassEntry("github.com/alice.gpg", "github.com", "alice", File("github.com/alice.gpg"))
            val form = AutofillForm.Otp(OtpFormFields(listOf(View(context).autofillId)))

            val activity = buildActivity(target, "4111\notpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ\n")
            activity.runAuthenticate(cardEntry, form)
            ShadowLooper.idleMainLooper()

            assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
            assertEquals(
                listOf(loginEntry),
                history.suggestOtp(target, listOf(loginEntry), emptyList(), listOf(cardEntry, loginEntry)),
            )
        }

    @Test
    fun `an empty OTP fill shows the user message toast and finishes canceled`() =
        testScope.runTest {
            val target = FillTarget.Web("github.com")
            val loginOnly = PassEntry("github.com/alice.gpg", "github.com", "alice", File("github.com/alice.gpg"))
            val form = AutofillForm.Otp(OtpFormFields(listOf(View(context).autofillId)))

            val activity = buildActivity(target, "s3cr3t\n")
            activity.runAuthenticate(loginOnly, form)
            ShadowLooper.idleMainLooper()

            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
            assertEquals("no otp code in this entry", ShadowToast.getTextOfLatestToast())
        }

    @Test
    fun `an empty fill without a user message finishes canceled with no toast`() =
        testScope.runTest {
            val target = FillTarget.Web("github.com")
            val otpOnly = PassEntry("otp/github/alice.gpg", "github", "alice", File("otp/github/alice.gpg"))
            val form = AutofillForm.Login(View(context).autofillId, View(context).autofillId)

            val activity = buildActivity(target, "otpauth://totp/test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ\n")
            activity.runAuthenticate(otpOnly, form)
            ShadowLooper.idleMainLooper()

            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
            assertNull(ShadowToast.getTextOfLatestToast())
        }

    private fun buildActivity(
        target: FillTarget,
        plaintext: String,
    ): TestAutofillActivity {
        val intent = Intent(context, TestAutofillActivity::class.java).apply { target.putInto(this) }
        val activity = Robolectric.buildActivity(TestAutofillActivity::class.java, intent).create().get()
        activity.decryption =
            object : Decryption {
                override suspend fun decrypt(
                    entry: PassEntry,
                    activity: FragmentActivity,
                ): DecryptedEntry = DecryptedEntry(entry, EntryText.read(plaintext), byteArrayOf())
            }
        activity.autofillHistory = history
        activity.clock = Clock.fixed(Instant.ofEpochSecond(59L), ZoneOffset.UTC)
        return activity
    }

    class TestAutofillActivity : AutofillBaseActivity() {
        fun runAuthenticate(
            entry: PassEntry,
            form: AutofillForm,
        ) = authenticate(entry, form)
    }
}
