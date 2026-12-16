// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.fragment.app.FragmentActivity
import com.zangetsu101.pass.keymanagement.crypto.BiometricCryptoStore
import com.zangetsu101.pass.keymanagement.session.BiometricPrompter
import com.zangetsu101.pass.keymanagement.session.SessionAlarm
import com.zangetsu101.pass.keymanagement.session.SessionManager
import com.zangetsu101.pass.keymanagement.session.SessionTimer
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.NullCipher

/**
 * The real [SessionManager] over real [preferences], with fakes for the Android Keystore, the biometric prompt,
 * the timer notification, `AlarmManager` and the clock.
 * Each [startManager] call is a new app process over the same [keyStore] and [preferences].
 * `getPassphrase` switches to `Dispatchers.Main`, so a test that calls it must set the main dispatcher.
 */
internal class TestSession(
    private val scope: TestScope,
    val preferences: AppPreferences,
    maxBytes: Int,
) {
    val keyStore = InMemoryBiometricCryptoStore(maxBytes)
    val timer = FakeSessionTimer()
    val alarm = FakeSessionAlarm()
    val clock = scope.virtualClock()

    /** The wall-clock time of the last boot. The default is long before [START], so every session is from this boot. */
    var bootTime = 0L

    fun startManager() =
        SessionManager(
            keyStore = keyStore,
            biometricPrompter = ApprovingBiometricPrompter,
            sessionTimer = timer,
            sessionAlarm = alarm,
            bootTime = { bootTime },
            appPreferences = preferences,
            clock = clock,
            scope = scope.foregroundScope(),
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        )
}

/** A [TestSession] with its preferences in [directory]. The default [maxBytes] is the limit of the Android Keystore key. */
internal fun TestScope.testSession(
    directory: File,
    maxBytes: Int = 190,
) = TestSession(this, testAppPreferences(directory, eager = true), maxBytes)

/** Wall-clock time that starts at [START] and moves with the virtual time of the test scheduler. */
internal fun TestScope.virtualClock(): Clock =
    object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()

        override fun instant(): Instant = START.plusMillis(testScheduler.currentTime)
    }

internal const val MINUTE = 60_000L

private val START: Instant = Instant.ofEpochMilli(1_700_000_000_000L)

/** Keeps the bytes in memory, in place of the Android Keystore. The cipher does not change the bytes. */
internal class InMemoryBiometricCryptoStore(
    override val maxBytes: Int,
) : BiometricCryptoStore {
    private var data: ByteArray? = null
    private var invalidated = false

    /** The `preferStrongBox` value of the last [store]. */
    var preferredStrongBox: Boolean? = null
        private set

    override fun store(
        data: ByteArray,
        preferStrongBox: Boolean,
    ) {
        this.data = data.copyOf()
        preferredStrongBox = preferStrongBox
        invalidated = false
    }

    override fun getDecryptCipher(): Cipher {
        if (invalidated) throw KeyPermanentlyInvalidatedException()
        return NullCipher()
    }

    override fun get(cipher: Cipher): ByteArray = cipher.doFinal(checkNotNull(data) { "nothing is stored" })

    /** Reads the stored bytes with no prompt. */
    fun stored(): ByteArray? = data?.copyOf()

    override fun exists() = data != null

    override fun delete() {
        data = null
    }

    /** Makes the key unusable until the next [store], as a change to the enrolled biometrics does. */
    fun invalidate() {
        invalidated = true
    }
}

/** A biometric prompt that the user always approves. */
private object ApprovingBiometricPrompter : BiometricPrompter {
    override suspend fun prompt(
        activity: FragmentActivity,
        cipher: Cipher,
    ) = cipher
}

/** The timer notification. */
internal class FakeSessionTimer : SessionTimer {
    var running = false
        private set

    /** A stop just after a start crashes the real foreground service. */
    var starts = 0
        private set

    override fun start() {
        running = true
        starts++
    }

    override fun stop() {
        running = false
    }
}

/** The `AlarmManager` alarm that ends the session on wall-clock time. */
internal class FakeSessionAlarm : SessionAlarm {
    /** The wall-clock time of the scheduled alarm, or `null` when no alarm is scheduled. */
    var scheduledAt: Long? = null
        private set

    override fun schedule(triggerAtMillis: Long) {
        scheduledAt = triggerAtMillis
    }

    override fun cancel() {
        scheduledAt = null
    }
}
