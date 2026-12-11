// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.gitsync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

/** Gives the directory of the local clone of the pass store. */
fun interface RepositoryLocation {
    suspend fun directory(): File
}

class ContextRepositoryLocation
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : RepositoryLocation {
        override suspend fun directory(): File = context.repositoryDirectory()
    }
