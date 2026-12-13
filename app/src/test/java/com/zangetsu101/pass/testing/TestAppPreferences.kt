// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.testing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.zangetsu101.pass.preferences.AppPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.io.File

/**
 * A real [AppPreferences] over a DataStore file in [directory].
 * The DataStore runs on the test scheduler, so `advanceUntilIdle` runs its reads and writes. It stops when the test ends.
 * With [eager], the DataStore starts its work at once on the calling thread. Then a `runBlocking` read on the test thread does not deadlock.
 * `SessionManager` makes such a read when it starts.
 * A new app process opens the file again. To do this in a test, give a [scope]. Cancel that scope before you open the file again.
 */
internal fun TestScope.testAppPreferences(
    directory: File,
    eager: Boolean = false,
    scope: CoroutineScope = if (eager) foregroundScope(UnconfinedTestDispatcher(testScheduler)) else foregroundScope(),
): AppPreferences = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "app_prefs.preferences_pb") })

/**
 * A scope for work that `advanceUntilIdle` must run, unlike `backgroundScope`. It is cancelled with `backgroundScope`.
 * Like the app background scope, one failed child does not cancel the others.
 */
internal fun TestScope.foregroundScope(dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
    CoroutineScope(dispatcher + SupervisorJob(backgroundScope.coroutineContext.job))
