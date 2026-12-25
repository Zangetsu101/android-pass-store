// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.content.Intent

sealed interface FillTarget {
    val storageKey: String
    val name: String

    fun putInto(intent: Intent) {
        intent.putExtra(EXTRA_KIND, if (this is Web) KIND_WEB else KIND_APP)
        intent.putExtra(EXTRA_NAME, name)
    }

    data class Web(
        val domain: String,
    ) : FillTarget {
        override val storageKey: String get() = "web:$domain"
        override val name: String get() = domain
    }

    data class App(
        val packageName: String,
    ) : FillTarget {
        override val storageKey: String get() = "app:$packageName"
        override val name: String get() = packageName
    }

    companion object {
        private const val EXTRA_KIND = "fill_target_kind"
        private const val EXTRA_NAME = "fill_target_name"
        private const val KIND_WEB = "web"
        private const val KIND_APP = "app"

        fun of(
            webDomain: String?,
            packageName: String,
        ): FillTarget = if (!webDomain.isNullOrBlank()) Web(webDomain) else App(packageName)

        fun from(intent: Intent): FillTarget? {
            val name = intent.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: return null
            return when (intent.getStringExtra(EXTRA_KIND)) {
                KIND_WEB -> Web(name)
                KIND_APP -> App(name)
                else -> null
            }
        }
    }
}
