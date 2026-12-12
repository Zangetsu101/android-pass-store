// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement.session

import androidx.fragment.app.FragmentActivity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CachingPassphraseProviderTest {
    private val testScheduler = TestCoroutineScheduler()
    private val testScope = TestScope(testScheduler)

    private val delegate: PassphraseProvider = mockk()
    private val sessionOperations: SessionOperations = mockk(relaxed = true)
    private val sessionStateFlow = MutableStateFlow<SessionState>(SessionState.Active)
    private val activity: FragmentActivity = mockk()
    private lateinit var provider: CachingPassphraseProvider

    @BeforeEach
    fun setUp() {
        every { sessionOperations.sessionState } returns sessionStateFlow
        provider =
            CachingPassphraseProvider(
                delegate = delegate,
                sessionOperations = sessionOperations,
                scope = testScope.backgroundScope,
            )
        testScope.runCurrent()
    }

    @AfterEach
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun `getPassphrase on cache miss returns the delegate passphrase and calls touchSession`() =
        testScope.runTest {
            coEvery { delegate.getPassphrase(any()) } returns "p1"

            val result = provider.getPassphrase(activity)

            assertEquals("p1", result)
            verify(exactly = 1) { sessionOperations.touchSession() }
        }

    @Test
    fun `getPassphrase on cache hit returns the cached passphrase and calls touchSession`() =
        testScope.runTest {
            coEvery { delegate.getPassphrase(any()) } returnsMany listOf("p1", "p2")
            provider.getPassphrase(activity)

            val result = provider.getPassphrase(activity)

            assertEquals("p1", result)
            verify(exactly = 2) { sessionOperations.touchSession() }
        }

    @Test
    fun `getPassphrase just before 5 minutes returns the cached passphrase`() =
        testScope.runTest {
            coEvery { delegate.getPassphrase(any()) } returnsMany listOf("p1", "p2")
            provider.getPassphrase(activity)

            advanceTimeBy(delayTimeMillis = 299_999L)

            assertEquals("p1", provider.getPassphrase(activity))
        }

    @Test
    fun `getPassphrase after 5 minutes asks the delegate again`() =
        testScope.runTest {
            coEvery { delegate.getPassphrase(any()) } returnsMany listOf("p1", "p2")
            provider.getPassphrase(activity)

            advanceTimeBy(delayTimeMillis = 300_001L)

            assertEquals("p2", provider.getPassphrase(activity))
        }

    @Test
    fun `Inactive session state clears the cache so the next call asks the delegate again`() =
        testScope.runTest {
            coEvery { delegate.getPassphrase(any()) } returnsMany listOf("p1", "p2")
            provider.getPassphrase(activity)

            sessionStateFlow.value = SessionState.Inactive(EndReason.MANUAL)
            runCurrent()

            assertEquals("p2", provider.getPassphrase(activity))
        }
}
