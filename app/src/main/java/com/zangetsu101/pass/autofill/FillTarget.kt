// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

sealed interface FillTarget {
    val storageKey: String
    val name: String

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
        fun of(
            webDomain: String?,
            packageName: String,
        ): FillTarget = if (!webDomain.isNullOrBlank()) Web(webDomain) else App(packageName)
    }
}
