// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import com.zangetsu101.pass.passstore.EntryType

internal sealed interface InitialEntryType {
    data object FromPath : InitialEntryType

    data class Fixed(
        val type: EntryType,
    ) : InitialEntryType
}

internal data class CreateEntryPolicy(
    val initialType: InitialEntryType,
    val allowTypeSwitch: Boolean,
    val autoSwitchToCardOnFolder: Boolean,
    val requireCardFolder: Boolean,
    val allowOverwrite: Boolean,
    val suggestExistingEntries: Boolean,
    val defaultCopyAfterSave: Boolean,
    val requiresSecurityCode: Boolean,
) {
    companion object {
        val Browser =
            CreateEntryPolicy(
                initialType = InitialEntryType.FromPath,
                allowTypeSwitch = true,
                autoSwitchToCardOnFolder = true,
                requireCardFolder = false,
                allowOverwrite = true,
                suggestExistingEntries = true,
                defaultCopyAfterSave = true,
                requiresSecurityCode = false,
            )

        fun autofillLogin() = autofill(EntryType.Login, requiresSecurityCode = false)

        fun autofillCard(requiresSecurityCode: Boolean) = autofill(EntryType.Card, requiresSecurityCode)

        private fun autofill(
            type: EntryType,
            requiresSecurityCode: Boolean,
        ) = CreateEntryPolicy(
            initialType = InitialEntryType.Fixed(type),
            allowTypeSwitch = false,
            autoSwitchToCardOnFolder = false,
            requireCardFolder = type == EntryType.Card,
            allowOverwrite = false,
            suggestExistingEntries = false,
            defaultCopyAfterSave = false,
            requiresSecurityCode = requiresSecurityCode,
        )
    }
}
