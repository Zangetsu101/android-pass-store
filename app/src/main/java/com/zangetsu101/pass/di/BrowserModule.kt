// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.di

import com.zangetsu101.pass.browser.AndroidBrowserClock
import com.zangetsu101.pass.browser.AndroidSecretClipboard
import com.zangetsu101.pass.browser.BrowserClock
import com.zangetsu101.pass.browser.SecretClipboard
import dagger.Binds
import dagger.Module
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
