// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.zangetsu101.pass.passstore.PassEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AutofillHistoryTest {
    private lateinit var testScope: TestScope
    private lateinit var tempFile: File
    private lateinit var history: AutofillHistory

    private val visa = card("cards/visa/daily")
    private val amex = card("cards/amex/travel")
    private val master = card("cards/master/backup")
    private val cards = listOf(visa, amex, master)

    @BeforeEach
    fun setup() {
        testScope = TestScope(UnconfinedTestDispatcher())
        tempFile = File.createTempFile("autofill_history_test", ".preferences_pb")
        history = AutofillHistory(PreferenceDataStoreFactory.create(scope = testScope, produceFile = { tempFile }))
    }

    @AfterEach
    fun teardown() {
        testScope.cancel()
        tempFile.delete()
    }

    @Test
    fun `the entry that was filled last on a target comes first on that target`() =
        testScope.runTest {
            history.record("payments.google.com", master)

            assertEquals(listOf(master, visa, amex), history.rank("payments.google.com", cards))
        }

    @Test
    fun `the card that was filled last on another target comes first on a new target`() =
        testScope.runTest {
            history.record("payments.google.com", amex)

            assertEquals(listOf(amex, visa, master), history.rank("shop.example.com", cards))
        }

    @Test
    fun `the last card of the target comes before the last card of another target`() =
        testScope.runTest {
            history.record("payments.google.com", master)
            history.record("shop.example.com", amex)

            assertEquals(listOf(master, amex, visa), history.rank("payments.google.com", cards))
        }

    @Test
    fun `a login that was filled on another target does not change the order`() =
        testScope.runTest {
            val alice = entry("github.com/alice")
            val bob = entry("github.com/bob")
            history.record("gist.github.com", bob)

            assertEquals(listOf(alice, bob), history.rank("github.com", listOf(alice, bob)))
        }

    @Test
    fun `a remembered login is suggested even when the target has no matches`() =
        testScope.runTest {
            val login = entry("example.net/alice")
            history.record("web:com.example", login)

            assertEquals(listOf(login), history.suggestLogins("web:com.example", "com.example", emptyList(), listOf(login)))
            assertEquals(emptyList<PassEntry>(), history.suggestLogins("app:com.example", "com.example", emptyList(), listOf(login)))
        }

    @Test
    fun `older history can reorder matches for a target but cannot add suggestions`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val entries = listOf(alice, bob)
            history.record("example.com", bob)

            assertEquals(listOf(bob, alice), history.suggestLogins("web:example.com", "example.com", entries, entries))
            assertEquals(emptyList<PassEntry>(), history.suggestLogins("web:example.com", "example.com", emptyList(), entries))
        }

    @Test
    fun `a remembered login that also matches appears once at the top`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val matches = listOf(alice, bob)
            history.record("web:example.com", bob)

            assertEquals(listOf(bob, alice), history.suggestLogins("web:example.com", "example.com", matches, matches))
        }

    @Test
    fun `a removed login leaves the ordinary matches in place`() =
        testScope.runTest {
            val matches = listOf(entry("example.com/alice"))
            history.record("web:example.com", entry("example.net/bob"))

            assertEquals(matches, history.suggestLogins("web:example.com", "example.com", matches, matches))
        }

    @Test
    fun `login suggestions leave out Card Entries`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val matches = listOf(visa, alice)

            assertEquals(listOf(alice), history.suggestLogins("web:example.com", "example.com", matches, matches))
        }

    @Test
    fun `the login for the Fill Target wins over the login for the legacy Fill Target`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val carol = entry("example.com/carol")
            val matches = listOf(alice, bob, carol)
            history.record("example.com", carol)
            history.record("web:example.com", bob)

            assertEquals(listOf(bob, alice, carol), history.suggestLogins("web:example.com", "example.com", matches, matches))
        }

    @Test
    fun `login suggestions keep the matches without Card Entries when the read of the Autofill History fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))
            val alice = entry("example.com/alice")

            assertEquals(listOf(alice), broken.suggestLogins("web:example.com", "example.com", listOf(visa, alice), listOf(alice)))
        }

    @Test
    fun `login suggestions keep the matches without Card Entries when the read of the Autofill History does not finish`() =
        testScope.runTest {
            val stuck = AutofillHistory(FailingWriteStore(flow { awaitCancellation() }))
            val alice = entry("example.com/alice")

            assertEquals(listOf(alice), stuck.suggestLogins("web:example.com", "example.com", listOf(visa, alice), listOf(alice)))
        }

    @Test
    fun `a login and a card on the same target are remembered separately`() =
        testScope.runTest {
            val alice = entry("amazon.com/alice")
            val bob = entry("amazon.com/bob")
            history.record("amazon.com", bob)
            history.record("amazon.com", master)
            history.record("shop.example.com", amex)

            assertEquals(listOf(bob, alice), history.rank("amazon.com", listOf(alice, bob)))
            assertEquals(listOf(master, amex, visa), history.rank("amazon.com", cards))
        }

    @Test
    fun `a remembered entry that is not a candidate does not change the order`() =
        testScope.runTest {
            history.record("payments.google.com", card("cards/old/removed"))

            assertEquals(cards, history.rank("payments.google.com", cards))
        }

    @Test
    fun `clear removes all remembered entries`() =
        testScope.runTest {
            history.record("payments.google.com", master)

            history.clear()

            assertEquals(cards, history.rank("payments.google.com", cards))
            assertEquals(cards, history.rank("shop.example.com", cards))
        }

    @Test
    fun `rank keeps the order when the read of the history fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))

            assertEquals(cards, broken.rank("payments.google.com", cards))
        }

    @Test
    fun `rank keeps the order when the read of the history does not finish`() =
        testScope.runTest {
            val stuck = AutofillHistory(FailingWriteStore(flow { awaitCancellation() }))

            assertEquals(cards, stuck.rank("payments.google.com", cards))
        }

    @Test
    fun `record does not fail when the write of the history fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))

            broken.record("payments.google.com", master)
        }

    @Test
    fun `OTP suggestions rank remembered OTP, then remembered login, then domain matches, then otp folder matches`() =
        testScope.runTest {
            val rememberedOtp = entry("otp/other/alice")
            val rememberedLogin = entry("work/git/alice")
            val domainMatch = entry("github.com/bob")
            val otpDashMatch = entry("otp/github-com/carol")
            val otpLabelMatch = entry("otp/github/dave")
            val unrelatedOtp = entry("otp/gitlab/erin")
            val indexed = listOf(rememberedOtp, rememberedLogin, domainMatch, otpDashMatch, otpLabelMatch, unrelatedOtp, visa)

            history.record("web:github.com", rememberedLogin, FillKind.Login)
            history.record("web:github.com", rememberedOtp, FillKind.Otp)

            assertEquals(
                listOf(rememberedOtp, rememberedLogin, domainMatch, otpDashMatch, otpLabelMatch),
                history.suggestOtp(
                    fillTarget = "web:github.com",
                    legacyFillTarget = "github.com",
                    matches = listOf(visa, domainMatch),
                    indexedEntries = indexed,
                    webDomain = "github.com",
                    packageName = "com.android.chrome",
                ),
            )
        }

    @Test
    fun `an OTP fill is remembered separately from login and card history on the same target`() =
        testScope.runTest {
            val loginEntry = entry("github.com/alice")
            val otpEntry = entry("otp/github/alice")
            val indexed = listOf(loginEntry, otpEntry, visa)

            history.record("web:github.com", loginEntry, FillKind.Login)
            history.record("web:github.com", otpEntry, FillKind.Otp)
            history.record("github.com", master, FillKind.Card)

            assertEquals(
                listOf(loginEntry),
                history.suggestLogins("web:github.com", "github.com", listOf(loginEntry), indexed),
            )
            assertEquals(
                listOf(otpEntry, loginEntry),
                history.suggestOtp("web:github.com", "github.com", listOf(loginEntry), indexed, "github.com", "com.android.chrome"),
            )
            assertEquals(listOf(master, visa, amex), history.rank("github.com", cards))
        }

    @Test
    fun `OTP folder matching resolves subdomains, ccSLDs, and native app packages without matching generic prefixes`() =
        testScope.runTest {
            val googleOtp = entry("otp/google/alice")
            val loginFolderOtp = entry("otp/login/trap")
            val coFolderOtp = entry("otp/co/trap")
            val coUkFolderOtp = entry("otp/co-uk/trap")
            val discordDashOtp = entry("otp/discord-com/alice")
            val discordOtp = entry("otp/discord/alice")
            val androidFolderOtp = entry("otp/android/trap")
            val indexed =
                listOf(googleOtp, loginFolderOtp, coFolderOtp, coUkFolderOtp, discordOtp, discordDashOtp, androidFolderOtp)

            assertEquals(
                listOf(googleOtp),
                history.suggestOtp(
                    fillTarget = "web:login.google.co.uk",
                    legacyFillTarget = "login.google.co.uk",
                    matches = emptyList(),
                    indexedEntries = indexed,
                    webDomain = "login.google.co.uk",
                    packageName = "com.android.chrome",
                ),
            )

            assertEquals(
                listOf(discordDashOtp, discordOtp),
                history.suggestOtp(
                    fillTarget = "app:com.discord.android",
                    legacyFillTarget = "com.discord.android",
                    matches = emptyList(),
                    indexedEntries = indexed,
                    webDomain = null,
                    packageName = "com.discord.android",
                ),
            )
        }

    @Test
    fun `OTP suggestions deduplicate entries and fall back to matches when the history read fails`() =
        testScope.runTest {
            val shared = entry("github.com/alice")
            val otpFolder = entry("otp/github-com/alice")
            val indexed = listOf(shared, otpFolder)

            history.record("web:github.com", shared, FillKind.Login)
            history.record("web:github.com", shared, FillKind.Otp)

            assertEquals(
                listOf(shared, otpFolder),
                history.suggestOtp("web:github.com", "github.com", listOf(shared), indexed, "github.com", "com.android.chrome"),
            )

            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))
            assertEquals(
                listOf(shared, otpFolder),
                broken.suggestOtp("web:github.com", "github.com", listOf(visa, shared), indexed, "github.com", "com.android.chrome"),
            )
        }

    @Test
    fun `an OTP entry directly under otp root without an issuer folder is not matched as issuer otp`() =
        testScope.runTest {
            val flatOtp = entry("otp/alice")
            assertEquals(
                emptyList<PassEntry>(),
                history.suggestOtp(
                    "web:otp.example.com",
                    "otp.example.com",
                    emptyList(),
                    listOf(flatOtp),
                    "otp.example.com",
                    "com.otp.app",
                ),
            )
        }

    private class FailingWriteStore(
        override val data: Flow<Preferences>,
    ) : DataStore<Preferences> {
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = error("broken store")
    }

    private fun card(path: String) = entry(path, isCard = true)

    private fun entry(
        path: String,
        isCard: Boolean = false,
    ): PassEntry {
        val segments = path.split("/")
        return PassEntry(
            path = path,
            domain = segments[segments.size - 2],
            username = segments.last(),
            encryptedFile = File("$path.gpg"),
            isCard = isCard,
        )
    }
}
