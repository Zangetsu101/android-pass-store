// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.di

import android.content.Context
import com.zangetsu101.pass.BuildConfig
import com.zangetsu101.pass.update.ApkInstaller
import com.zangetsu101.pass.update.GitHubReleaseSource
import com.zangetsu101.pass.update.InstalledVersion
import com.zangetsu101.pass.update.PackageInstallerApkInstaller
import com.zangetsu101.pass.update.ReleaseSource
import com.zangetsu101.pass.update.UpdateHttp
import com.zangetsu101.pass.update.UrlConnectionUpdateHttp
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.time.Clock
import javax.inject.Named

@Module
@InstallIn(SingletonComponent::class)
abstract class UpdateModule {
    @Binds
    abstract fun bindReleaseSource(source: GitHubReleaseSource): ReleaseSource

    @Binds
    abstract fun bindUpdateHttp(http: UrlConnectionUpdateHttp): UpdateHttp

    @Binds
    abstract fun bindApkInstaller(installer: PackageInstallerApkInstaller): ApkInstaller

    companion object {
        @Provides
        fun provideInstalledVersion(): InstalledVersion = InstalledVersion(BuildConfig.VERSION_CODE.toLong(), BuildConfig.VERSION_NAME)

        @Provides
        fun provideClock(): Clock = Clock.systemUTC()

        @Provides
        @Named("updatesDir")
        fun provideUpdatesDir(
            @ApplicationContext context: Context,
        ): File = File(context.cacheDir, "updates")
    }
}
