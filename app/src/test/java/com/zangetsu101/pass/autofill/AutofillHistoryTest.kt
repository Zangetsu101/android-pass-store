// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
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
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var history: AutofillHistory

    private val visa = card("cards/visa/daily")
    private val amex = card("cards/amex/travel")
    private val master = card("cards/master/backup")
    private val cards = listOf(visa, amex, master)

    private val payments = FillTarget.Web("payments.google.com")
    private val shop = FillTarget.Web("shop.example.com")

    @BeforeEach
    fun setup() {
        testScope = TestScope(UnconfinedTestDispatcher())
        tempFile = File.createTempFile("autofill_history_test", ".preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = testScope, produceFile = { tempFile })
        history = AutofillHistory(dataStore)
    }

    @AfterEach
    fun teardown() {
        testScope.cancel()
        tempFile.delete()
    }

    @Test
    fun `the entry that was filled last on a target comes first on that target`() =
        testScope.runTest {
            history.record(payments, master)

            assertEquals(listOf(master, visa, amex), history.rank(payments, cards))
        }

    @Test
    fun `the card that was filled last on another target comes first on a new target`() =
        testScope.runTest {
            history.record(payments, amex)

            assertEquals(listOf(amex, visa, master), history.rank(shop, cards))
        }

    @Test
    fun `the last card of the target comes before the last card of another target`() =
        testScope.runTest {
            history.record(payments, master)
            history.record(shop, amex)

            assertEquals(listOf(master, amex, visa), history.rank(payments, cards))
        }

    @Test
    fun `a login that was filled on another target does not change the order`() =
        testScope.runTest {
            val alice = entry("github.com/alice")
            val bob = entry("github.com/bob")
            history.record(FillTarget.Web("gist.github.com"), bob)

            assertEquals(listOf(alice, bob), history.rank(FillTarget.Web("github.com"), listOf(alice, bob)))
        }

    @Test
    fun `a remembered login is suggested even when the target has no matches`() =
        testScope.runTest {
            val login = entry("example.net/alice")
            history.record(FillTarget.Web("com.example"), login)

            assertEquals(listOf(login), history.suggestLogins(FillTarget.Web("com.example"), emptyList(), listOf(login)))
            assertEquals(emptyList<PassEntry>(), history.suggestLogins(FillTarget.App("com.example"), emptyList(), listOf(login)))
        }

    @Test
    fun `older history can reorder matches for a target but cannot add suggestions`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val entries = listOf(alice, bob)
            dataStore.edit { it[stringPreferencesKey("login:example.com")] = bob.path }

            assertEquals(listOf(bob, alice), history.suggestLogins(FillTarget.Web("example.com"), entries, entries))
            assertEquals(emptyList<PassEntry>(), history.suggestLogins(FillTarget.Web("example.com"), emptyList(), entries))
        }

    @Test
    fun `a remembered login that also matches appears once at the top`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val matches = listOf(alice, bob)
            history.record(FillTarget.Web("example.com"), bob)

            assertEquals(listOf(bob, alice), history.suggestLogins(FillTarget.Web("example.com"), matches, matches))
        }

    @Test
    fun `a removed login leaves the ordinary matches in place`() =
        testScope.runTest {
            val matches = listOf(entry("example.com/alice"))
            history.record(FillTarget.Web("example.com"), entry("example.net/bob"))

            assertEquals(matches, history.suggestLogins(FillTarget.Web("example.com"), matches, matches))
        }

    @Test
    fun `login suggestions leave out Card Entries`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val matches = listOf(visa, alice)

            assertEquals(listOf(alice), history.suggestLogins(FillTarget.Web("example.com"), matches, matches))
        }

    @Test
    fun `the login for the Fill Target wins over the login for the legacy Fill Target`() =
        testScope.runTest {
            val alice = entry("example.com/alice")
            val bob = entry("example.com/bob")
            val carol = entry("example.com/carol")
            val matches = listOf(alice, bob, carol)
            dataStore.edit { it[stringPreferencesKey("login:example.com")] = carol.path }
            history.record(FillTarget.Web("example.com"), bob)

            assertEquals(listOf(bob, alice, carol), history.suggestLogins(FillTarget.Web("example.com"), matches, matches))
        }

    @Test
    fun `login suggestions keep the matches without Card Entries when the read of the Autofill History fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))
            val alice = entry("example.com/alice")

            assertEquals(listOf(alice), broken.suggestLogins(FillTarget.Web("example.com"), listOf(visa, alice), listOf(alice)))
        }

    @Test
    fun `login suggestions keep the matches without Card Entries when the read of the Autofill History does not finish`() =
        testScope.runTest {
            val stuck = AutofillHistory(FailingWriteStore(flow { awaitCancellation() }))
            val alice = entry("example.com/alice")

            assertEquals(listOf(alice), stuck.suggestLogins(FillTarget.Web("example.com"), listOf(visa, alice), listOf(alice)))
        }

    @Test
    fun `a login and a card on the same target are remembered separately`() =
        testScope.runTest {
            val amazon = FillTarget.Web("amazon.com")
            val alice = entry("amazon.com/alice")
            val bob = entry("amazon.com/bob")
            history.record(amazon, bob)
            history.record(amazon, master)
            history.record(shop, amex)

            assertEquals(listOf(bob, alice), history.rank(amazon, listOf(alice, bob)))
            assertEquals(listOf(master, amex, visa), history.rank(amazon, cards))
        }

    @Test
    fun `a remembered entry that is not a candidate does not change the order`() =
        testScope.runTest {
            history.record(payments, card("cards/old/removed"))

            assertEquals(cards, history.rank(payments, cards))
        }

    @Test
    fun `clear removes all remembered entries`() =
        testScope.runTest {
            history.record(payments, master)

            history.clear()

            assertEquals(cards, history.rank(payments, cards))
            assertEquals(cards, history.rank(shop, cards))
        }

    @Test
    fun `rank keeps the order when the read of the history fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))

            assertEquals(cards, broken.rank(payments, cards))
        }

    @Test
    fun `rank keeps the order when the read of the history does not finish`() =
        testScope.runTest {
            val stuck = AutofillHistory(FailingWriteStore(flow { awaitCancellation() }))

            assertEquals(cards, stuck.rank(payments, cards))
        }

    @Test
    fun `record does not fail when the write of the history fails`() =
        testScope.runTest {
            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))

            broken.record(payments, master)
        }

    @Test
    fun `OTP suggestions rank remembered OTP, then remembered login, then domain matches, then otp folder matches`() =
        testScope.runTest {
            val github = FillTarget.Web("github.com")
            val rememberedOtp = entry("otp/other/alice")
            val rememberedLogin = entry("work/git/alice")
            val domainMatch = entry("github.com/bob")
            val otpFolderMatch = entry("otp/github-com/carol")
            val indexed = listOf(rememberedOtp, rememberedLogin, domainMatch, otpFolderMatch, visa)

            history.record(github, rememberedLogin, FillKind.Login)
            history.record(github, rememberedOtp, FillKind.Otp)

            assertEquals(
                listOf(rememberedOtp, rememberedLogin, domainMatch, otpFolderMatch),
                history.suggestOtp(
                    target = github,
                    matches = listOf(visa, domainMatch),
                    otpFolderMatches = listOf(visa, otpFolderMatch),
                    indexedEntries = indexed,
                ),
            )
        }

    @Test
    fun `an OTP fill is remembered separately from login and card history on the same target`() =
        testScope.runTest {
            val github = FillTarget.Web("github.com")
            val loginEntry = entry("github.com/alice")
            val otpEntry = entry("otp/github/alice")
            val indexed = listOf(loginEntry, otpEntry, visa)

            history.record(github, master, FillKind.Card)
            history.record(github, loginEntry, FillKind.Login)
            history.record(github, otpEntry, FillKind.Otp)

            assertEquals(
                listOf(loginEntry),
                history.suggestLogins(github, listOf(loginEntry), indexed),
            )
            assertEquals(
                listOf(otpEntry, loginEntry),
                history.suggestOtp(github, listOf(loginEntry), listOf(otpEntry), indexed),
            )
            assertEquals(listOf(master, visa, amex), history.rank(github, cards))
            assertEquals(listOf(master, visa, amex), history.rank(FillTarget.Web("other.example.com"), cards))
        }

    @Test
    fun `OTP suggestions ignore a remembered OTP entry that was deleted or is a Card Entry`() =
        testScope.runTest {
            val github = FillTarget.Web("github.com")
            val domainMatch = entry("github.com/alice")
            val deletedOtp = entry("otp/github/removed")

            history.record(github, deletedOtp, FillKind.Otp)
            assertEquals(
                listOf(domainMatch),
                history.suggestOtp(github, listOf(domainMatch), emptyList(), listOf(domainMatch)),
            )

            history.record(github, visa, FillKind.Otp)
            assertEquals(
                listOf(domainMatch),
                history.suggestOtp(github, listOf(domainMatch), emptyList(), listOf(domainMatch, visa)),
            )
        }

    @Test
    fun `OTP suggestions deduplicate entries and fall back to matches when the history read fails`() =
        testScope.runTest {
            val github = FillTarget.Web("github.com")
            val shared = entry("github.com/alice")
            val otpFolder = entry("otp/github-com/alice")
            val indexed = listOf(shared, otpFolder)

            history.record(github, shared, FillKind.Login)
            history.record(github, shared, FillKind.Otp)

            assertEquals(
                listOf(shared, otpFolder),
                history.suggestOtp(github, listOf(shared), listOf(otpFolder), indexed),
            )

            val broken = AutofillHistory(FailingWriteStore(flow { error("broken store") }))
            assertEquals(
                listOf(shared, otpFolder),
                broken.suggestOtp(github, listOf(visa, shared), listOf(otpFolder), indexed),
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
