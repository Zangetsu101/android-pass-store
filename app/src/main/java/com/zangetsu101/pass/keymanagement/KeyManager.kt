// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.keymanagement

import com.zangetsu101.pass.keymanagement.crypto.CryptoStore
import com.zangetsu101.pass.keymanagement.session.SessionOperations
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KeyManager
    @Inject
    constructor(
        private val sessionOperations: SessionOperations,
        private val cryptoStores: Set<@JvmSuppressWildcards CryptoStore>,
    ) : KeyManagement {
        override fun clearAllKeys() {
            val steps: List<() -> Unit> = listOf({ sessionOperations.endSession() }) + cryptoStores.map { store -> store::delete }
            val failures =
                steps.mapNotNull { step ->
                    try {
                        step()
                        null
                    } catch (failure: Exception) {
                        failure
                    }
                }
            failures.firstOrNull()?.let { first ->
                failures.drop(1).forEach(first::addSuppressed)
                throw first
            }
        }
    }
