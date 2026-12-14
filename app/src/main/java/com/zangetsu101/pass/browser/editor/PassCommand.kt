// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.editor

import com.zangetsu101.pass.generator.DEFAULT_LENGTH
import com.zangetsu101.pass.generator.GeneratorSettings
import com.zangetsu101.pass.passstore.PasswordSource

/** One word of a command. The preview shows flags and the length in the warning color. */
internal data class CommandPart(
    val text: String,
    val highlighted: Boolean = false,
)

/** The `pass` command that does the same thing as a save. [charset] is the character set that no flag can express. */
@ConsistentCopyVisibility
internal data class PassCommand private constructor(
    val parts: List<CommandPart>,
    val charset: String? = null,
) {
    companion object {
        fun insert(
            path: String,
            multiline: Boolean,
            force: Boolean,
        ) = PassCommand(listOfNotNull(CommandPart("pass insert"), highlight("-m", multiline), highlight("-f", force), CommandPart(path)))

        /** `pass otp insert` makes an OTP-only Entry. */
        fun otpInsert(path: String) = PassCommand(listOf(CommandPart("pass otp insert"), CommandPart(path)))

        /** `pass otp append` adds an OTP Line to an entry. With `-f`, it replaces the OTP Line that the entry has. */
        fun otpAppend(
            path: String,
            force: Boolean,
        ) = PassCommand(listOfNotNull(CommandPart("pass otp append"), highlight("-f", force), CommandPart(path)))

        fun generate(
            path: String,
            settings: GeneratorSettings,
            copy: Boolean,
            force: Boolean,
        ) = generate(path, settings, highlight("-c", copy), highlight("-f", force))

        /** `pass generate -i` replaces only line 1 of the entry and keeps the rest of the file. */
        fun generateInPlace(
            path: String,
            settings: GeneratorSettings,
        ) = generate(path, settings, CommandPart("-i", highlighted = true))

        private fun generate(
            path: String,
            settings: GeneratorSettings,
            first: CommandPart?,
            force: CommandPart? = null,
        ) = PassCommand(
            listOfNotNull(
                CommandPart("pass generate"),
                first,
                highlight("-n", !settings.symbolsOn),
                force,
                CommandPart(path),
                highlight(settings.length.toString(), settings.length != DEFAULT_LENGTH),
            ),
            settings.charset,
        )

        private fun highlight(
            text: String,
            on: Boolean,
        ) = if (on) CommandPart(text, highlighted = true) else null
    }
}

internal data class SavePlan(
    val command: PassCommand,
    val passwordSource: PasswordSource,
    val secret: String,
) {
    override fun toString() = "SavePlan"
}
