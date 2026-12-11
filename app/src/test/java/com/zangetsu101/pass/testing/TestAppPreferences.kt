// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.File

/**
 * A real [AppPreferences] over a DataStore file in [directory].
 * The DataStore runs on the test scheduler, so `advanceUntilIdle` runs its reads and writes. It stops when the test ends.
 */
internal fun TestScope.testAppPreferences(directory: File) =
    AppPreferences(PreferenceDataStoreFactory.create(scope = foregroundScope()) { File(directory, "app_prefs.preferences_pb") })

/**
 * A scope for work that `advanceUntilIdle` must run, unlike `backgroundScope`. It is cancelled with `backgroundScope`.
 * Like the app background scope, one failed child does not cancel the others.
 */
internal fun TestScope.foregroundScope() =
    CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext.job))
