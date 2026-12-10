// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.zangetsu101.pass.browser.EntryBrowserRoute
import com.zangetsu101.pass.browser.EntryDetailRoute
import com.zangetsu101.pass.browser.NewEntryRoute
import com.zangetsu101.pass.onboarding.CloneProgressScreen
import com.zangetsu101.pass.onboarding.CloneProgressViewModel
import com.zangetsu101.pass.onboarding.CloneRepoScreen
import com.zangetsu101.pass.onboarding.CloneRepoViewModel
import com.zangetsu101.pass.onboarding.WelcomeScreen
import com.zangetsu101.pass.onboarding.WelcomeViewModel
import com.zangetsu101.pass.onboarding.gpgimport.GpgImportViewModel
import com.zangetsu101.pass.onboarding.gpgimport.OnboardingGpgImportScreen
import com.zangetsu101.pass.preferences.AppPreferences
import com.zangetsu101.pass.session.SessionStartScreen
import com.zangetsu101.pass.session.SessionStartViewModel
import com.zangetsu101.pass.settings.SettingsScreen
import com.zangetsu101.pass.settings.SettingsViewModel
import com.zangetsu101.pass.syncpanel.SyncPanelScreen
import com.zangetsu101.pass.syncpanel.SyncPanelViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds

@Serializable data object Splash : NavKey

@Serializable data object Welcome : NavKey

@Serializable data object GpgImport : NavKey

@Serializable data object CloneRepo : NavKey

@Serializable data class OnboardingClone(
    val remoteUrl: String,
) : NavKey

@Serializable data class SessionStart(
    val returnEntryPath: String? = null,
) : NavKey

@Serializable data object EntryBrowser : NavKey

@Serializable data class EntryDetail(
    val entryPath: String,
) : NavKey

@Serializable data class NewEntry(
    val initialPath: String,
) : NavKey

@Serializable data object SyncPanel : NavKey

@Serializable data object Settings : NavKey

@Composable
fun PassAndroidNavHost(
    appPreferences: AppPreferences,
    setLightStatusBarIcons: (Boolean) -> Unit,
) {
    val backStack = rememberNavBackStack(Splash)
    var addedPath by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDestination = backStack.lastOrNull()
    val useLightStatusBarIcons = currentDestination == EntryBrowser || currentDestination is NewEntry
    LaunchedEffect(useLightStatusBarIcons) { setLightStatusBarIcons(useLightStatusBarIcons) }

    NavDisplay(
        backStack = backStack,
        onBack = { backStack.removeLastOrNull() },
        entryDecorators =
            listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
            ),
        entryProvider =
            entryProvider {
                entry<Splash> {
                    LaunchedEffect(Unit) {
                        val destDeferred =
                            async {
                                combine(appPreferences.remoteUrl, appPreferences.gpgImported) { url, gpgDone ->
                                    url to gpgDone
                                }.first().let { (url, gpgDone) ->
                                    when {
                                        url.isNotEmpty() -> EntryBrowser
                                        gpgDone -> CloneRepo
                                        else -> Welcome
                                    }
                                }
                            }
                        delay(1_500.milliseconds)
                        val dest = destDeferred.await()
                        backStack.clear()
                        backStack.add(dest)
                    }
                    SplashScreen()
                }

                entry<Welcome> {
                    val vm: WelcomeViewModel = hiltViewModel()
                    WelcomeScreen(vm) { backStack.add(GpgImport) }
                }

                entry<GpgImport> {
                    val vm: GpgImportViewModel = hiltViewModel()
                    OnboardingGpgImportScreen(vm) {
                        backStack.add(CloneRepo)
                    }
                }

                entry<CloneRepo> {
                    val vm: CloneRepoViewModel = hiltViewModel()
                    CloneRepoScreen(vm) { url ->
                        backStack.add(OnboardingClone(url))
                    }
                }

                entry<OnboardingClone> {
                    val vm =
                        hiltViewModel<CloneProgressViewModel, CloneProgressViewModel.Factory>(
                            creationCallback = { factory -> factory.create(it.remoteUrl) },
                        )
                    CloneProgressScreen(vm) {
                        backStack.clear()
                        backStack.add(EntryBrowser)
                    }
                }

                entry<SessionStart> {
                    val vm: SessionStartViewModel = hiltViewModel()
                    val returnEntryPath = it.returnEntryPath
                    SessionStartScreen(
                        viewModel = vm,
                        onSuccess = {
                            backStack.removeLastOrNull()
                            if (returnEntryPath != null) {
                                backStack.add(EntryDetail(returnEntryPath))
                            }
                        },
                    )
                }

                entry<EntryBrowser> {
                    val navVm: NavViewModel = hiltViewModel()
                    EntryBrowserRoute(
                        onOpenEntry = { entry -> backStack.add(navVm.detailDestination(entry.path)) },
                        onNewEntry = { backStack.add(NewEntry(it)) },
                        onOpenSettings = { backStack.add(Settings) },
                        onOpenSyncPanel = { backStack.add(SyncPanel) },
                        addedPath = addedPath,
                        onAddedPathHandled = { addedPath = null },
                    )
                }

                entry<NewEntry> {
                    val navVm: NavViewModel = hiltViewModel()
                    NewEntryRoute(
                        initialPath = it.initialPath,
                        onBack = { backStack.removeLastOrNull() },
                        onOpenEntry = { path ->
                            backStack.removeLastOrNull()
                            backStack.add(navVm.detailDestination(path))
                        },
                        onSaved = { path ->
                            addedPath = path
                            backStack.removeLastOrNull()
                        },
                    )
                }

                entry<EntryDetail> {
                    EntryDetailRoute(
                        entryPath = it.entryPath,
                        onBack = { backStack.removeLastOrNull() },
                        onSessionRequired = {
                            if (backStack.lastOrNull() == it) {
                                backStack.removeLastOrNull()
                                backStack.add(SessionStart(returnEntryPath = it.entryPath))
                            }
                        },
                    )
                }

                entry<SyncPanel> {
                    val vm: SyncPanelViewModel = hiltViewModel()
                    SyncPanelScreen(vm, onBack = { backStack.removeLastOrNull() })
                }

                entry<Settings> {
                    val vm: SettingsViewModel = hiltViewModel()
                    SettingsScreen(
                        viewModel = vm,
                        updateViewModel = hiltViewModel(),
                        onBack = { backStack.removeLastOrNull() },
                        onClearedData = {
                            backStack.clear()
                            backStack.add(Welcome)
                        },
                    )
                }
            },
    )
}

private fun NavViewModel.detailDestination(path: String): NavKey =
    if (requiresSessionStart()) SessionStart(returnEntryPath = path) else EntryDetail(path)
