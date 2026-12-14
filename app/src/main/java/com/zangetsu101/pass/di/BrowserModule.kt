// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.di

import com.zangetsu101.pass.browser.platform.AndroidBrowserClock
import com.zangetsu101.pass.browser.platform.AndroidSecretClipboard
import com.zangetsu101.pass.browser.platform.BrowserClock
import com.zangetsu101.pass.browser.platform.SecretClipboard
import com.zangetsu101.pass.passstore.EntryWriter
import com.zangetsu101.pass.passstore.InsertPathChecker
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal abstract class BrowserModule {
    @Binds
    abstract fun bindSecretClipboard(impl: AndroidSecretClipboard): SecretClipboard

    @Binds
    abstract fun bindBrowserClock(impl: AndroidBrowserClock): BrowserClock
}

@Module
@InstallIn(SingletonComponent::class)
internal object PathCheckModule {
    @Provides
    fun provideInsertPathChecker(writer: EntryWriter): InsertPathChecker = InsertPathChecker(writer::checkInsertPath)
}
