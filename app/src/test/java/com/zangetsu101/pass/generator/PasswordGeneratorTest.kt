// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.generator

import com.zangetsu101.pass.generator.CharacterSet.Digits
import com.zangetsu101.pass.generator.CharacterSet.Lower
import com.zangetsu101.pass.generator.CharacterSet.Symbols
import com.zangetsu101.pass.generator.CharacterSet.Upper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.Random

internal class PasswordGeneratorTest {
    private val alphanumeric = setOf(Upper, Lower, Digits)

    @ParameterizedTest
    @ValueSource(ints = [8, 9, 25, 127, 128])
    fun `a password has the length of the settings`(length: Int) {
        assertEquals(length, GeneratorSettings(length = length).generate(Random(1)).length)
    }

    @Test
    fun `the Generator Default is the pass generate default`() {
        val default = GeneratorSettings()
        assertEquals(25, default.length)
        assertEquals(setOf(Upper, Lower, Digits, Symbols), default.sets)
        assertEquals("!\"#\$%&'()*+,-./:;<=>?@[\\]^_`{|}~", default.symbols)
    }

    @Test
    fun `the length stays between 8 and 128`() {
        assertEquals(8, GeneratorSettings().withLength(3).length)
        assertEquals(128, GeneratorSettings().withLength(500).length)
        assertThrows(IllegalArgumentException::class.java) { GeneratorSettings(length = 7) }
        assertThrows(IllegalArgumentException::class.java) { GeneratorSettings(length = 129) }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("setChoices")
    fun `each set that is on appears and a set that is off never appears`(
        case: String,
        settings: GeneratorSettings,
        expectedSets: Set<CharacterSet>,
    ) {
        val random = Random(2)
        repeat(200) {
            val password = settings.generate(random)
            assertEquals(expectedSets, setsIn(password), password)
        }
    }

    @Test
    fun `only the allowed symbols appear`() {
        val random = Random(3)
        val settings = GeneratorSettings(symbols = "-_.")
        repeat(500) {
            val symbols = settings.generate(random).filterNot { it.isLetterOrDigit() }
            assertTrue(symbols.all { it in "-_." }, symbols)
        }
    }

    @Test
    fun `a fixed random source gives a fixed password`() {
        assertEquals("zj5-EpD9[kZuZgQK,2lhRD,5A", GeneratorSettings().generate(Random(42)))
        assertEquals("NVHuE5HDuGHAZ22m", GeneratorSettings(length = 16, sets = alphanumeric).generate(Random(42)))
    }

    @Test
    fun `a random value in the biased top range is rejected`() {
        val uppercase = GeneratorSettings(length = 8, sets = setOf(Upper))
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ", uppercase.pool)
        // 2^32 % 26 = 22, so the values from 4294967274 up are biased. 4294967273 % 26 = 25.
        val random = ScriptedRandom(listOf(4294967274L.toInt(), -1, 0, 1, 2, 3, 4, 5, 6, 4294967273L.toInt()))

        assertEquals("ABCDEFGZ", uppercase.generate(random))
    }

    @Test
    fun `the characters are close to uniform over many passwords`() {
        val random = Random(4)
        val settings = GeneratorSettings(length = 64)
        val counts = IntArray(128)
        repeat(2_000) { settings.generate(random).forEach { counts[it.code]++ } }
        val expected = 2_000.0 * 64 / 94
        val chiSquared = settings.pool.sumOf { (counts[it.code] - expected).let { diff -> diff * diff / expected } }

        // The 99.9th percentile of chi-squared with 93 degrees of freedom is about 135.
        assertTrue(chiSquared < 135, "chi-squared $chiSquared")
    }

    @Test
    fun `the symbol field keeps real symbols once each`() {
        assertEquals("!-_", GeneratorSettings().withSymbols("!a-1 _-!é").symbols)
    }

    @Test
    fun `a symbol in the symbol field turns symbols on`() {
        val symbolsOn = GeneratorSettings(sets = setOf(Lower)).withSymbols("-_")
        assertEquals(setOf(Lower, Symbols), symbolsOn.sets)
        assertEquals("-_", symbolsOn.symbols)
    }

    @Test
    fun `an empty symbol field turns symbols off and keeps the last list`() {
        val off = GeneratorSettings().withSymbols("-_.").withSymbols("abc")
        assertEquals(alphanumeric, off.sets)
        assertEquals("-_.", off.toggle(Symbols).symbols)
        assertTrue(Symbols in off.toggle(Symbols).sets)

        val symbolsOnly = GeneratorSettings(sets = setOf(Symbols), symbols = "-")
        assertEquals(symbolsOnly, symbolsOnly.withSymbols(""))
    }

    @Test
    fun `at least one set stays on`() {
        val digitsOnly = GeneratorSettings(sets = setOf(Digits))
        assertEquals(digitsOnly, digitsOnly.toggle(Digits))
        val noUpper = GeneratorSettings().toggle(Upper)
        assertEquals(setOf(Lower, Digits, Symbols), noUpper.sets)
        assertEquals(GeneratorSettings(), noUpper.toggle(Upper))
        assertThrows(IllegalArgumentException::class.java) { GeneratorSettings(sets = emptySet()) }
    }

    @Test
    fun `the summary and the note describe the settings`() {
        val default = GeneratorSettings()
        assertTrue(default.isDefault)
        assertEquals("25 · A–z 0–9 !@#", default.summary)
        assertEquals("* pass default", default.note)
        assertEquals(null, default.charset)

        assertTrue(default.withSymbols(ALL_SYMBOLS.reversed()).isDefault)

        val noSymbols = default.toggle(Symbols).withLength(32)
        assertFalse(noSymbols.isDefault)
        assertEquals("32 · A–z 0–9", noSymbols.summary)
        assertEquals("symbols off = -n", noSymbols.note)
        assertEquals(null, noSymbols.charset)

        val safe = default.withSymbols(SAFE_SYMBOLS).toggle(Lower)
        assertEquals("25 · A–Z 0–9 10 symbols", safe.summary)
        assertEquals("custom set · app-side charset", safe.note)
        assertEquals("A–Z 0–9  !@#\$%^&*-_", safe.charset)

        assertEquals("25 · a–z 3 symbols", GeneratorSettings(sets = setOf(Lower, Symbols), symbols = "-_.").summary)
        assertEquals("25 · 0–9", GeneratorSettings(sets = setOf(Digits)).summary)
        assertEquals("25 · A–z", GeneratorSettings(sets = setOf(Upper, Lower)).summary)
        assertEquals("custom set · app-side charset", GeneratorSettings(sets = setOf(Upper, Lower, Symbols)).note)
        assertEquals("A–z  all symbols", GeneratorSettings(sets = setOf(Upper, Lower, Symbols)).charset)
        assertEquals("a–z 0–9", GeneratorSettings(sets = setOf(Lower, Digits)).charset)
        assertEquals("A–Z 0–9  all symbols", default.toggle(Lower).charset)
    }

    @Test
    fun `the strength of a generated password uses the size of the pool`() {
        // 25 × log2(94) = 163.9
        assertEquals(Strength(164, StrengthLevel.Excellent), GeneratorSettings().strength())
        // 16 × log2(62) = 95.3
        assertEquals(Strength(95, StrengthLevel.Strong), GeneratorSettings(length = 16, sets = alphanumeric).strength())
        // 8 × log2(26) = 37.6
        assertEquals(Strength(38, StrengthLevel.Weak), GeneratorSettings(length = 8, sets = setOf(Upper)).strength())
        assertEquals("excellent · 164 bits", GeneratorSettings().strength().label)
        assertEquals(4, GeneratorSettings().strength().level.segments)
    }

    @Test
    fun `the strength of a typed password uses the sets that it contains`() {
        assertEquals(Strength(0, StrengthLevel.Weak), typedPasswordStrength(""))
        // 13 × log2(26) = 61.1
        assertEquals(Strength(61, StrengthLevel.Fair), typedPasswordStrength("abcdefghijklm"))
        // 10 × log2(10) = 33.2
        assertEquals(Strength(33, StrengthLevel.Weak), typedPasswordStrength("0123456789"))
        // 16 × log2(26 + 10 + 32) = 97.4
        assertEquals(Strength(97, StrengthLevel.Strong), typedPasswordStrength("abcdefgh1234!@#$"))
        // A character outside the four sets adds nothing to the pool. The pool has at least 2 characters, so 4 × log2(2) = 4.
        assertEquals(Strength(4, StrengthLevel.Weak), typedPasswordStrength("éééé"))
        // 20 × log2(94) = 131.1
        assertEquals(Strength(131, StrengthLevel.Excellent), typedPasswordStrength("Aa1!Aa1!Aa1!Aa1!Aa1!"))
    }

    @Test
    fun `the strength levels start at 60, 90 and 128 bits`() {
        assertEquals(StrengthLevel.Weak, StrengthLevel.of(59))
        assertEquals(StrengthLevel.Fair, StrengthLevel.of(60))
        assertEquals(StrengthLevel.Fair, StrengthLevel.of(89))
        assertEquals(StrengthLevel.Strong, StrengthLevel.of(90))
        assertEquals(StrengthLevel.Strong, StrengthLevel.of(127))
        assertEquals(StrengthLevel.Excellent, StrengthLevel.of(128))
    }

    @Test
    fun `a draft reports a typed password until the next regenerate`() {
        val random = Random(6)
        val draft = PasswordDraft.generate(random)
        assertTrue(draft.generated)
        assertEquals(Strength(164, StrengthLevel.Excellent), draft.strength)

        val typed = draft.type(" abc def\t")
        assertEquals("abcdef", typed.password)
        assertFalse(typed.generated)
        // 6 × log2(26) = 28.2
        assertEquals(Strength(28, StrengthLevel.Weak), typed.strength)

        val longer = typed.withSettings(typed.settings.withLength(32), random)
        assertTrue(longer.generated)
        assertEquals(32, longer.password.length)
        assertEquals("PasswordDraft", longer.toString())
    }

    private fun setsIn(password: String) =
        setOfNotNull(
            Upper.takeIf { password.any { it in 'A'..'Z' } },
            Lower.takeIf { password.any { it in 'a'..'z' } },
            Digits.takeIf { password.any { it in '0'..'9' } },
            Symbols.takeIf { password.any { !it.isLetterOrDigit() } },
        )

    private class ScriptedRandom(
        values: List<Int>,
    ) : Random() {
        private val values = values.iterator()

        override fun next(bits: Int): Int = values.next() ushr (32 - bits)
    }

    companion object {
        @JvmStatic
        fun setChoices(): List<Arguments> =
            listOf(
                Arguments.of("the default", GeneratorSettings(), setOf(Upper, Lower, Digits, Symbols)),
                Arguments.of("length 8", GeneratorSettings(length = 8), setOf(Upper, Lower, Digits, Symbols)),
                Arguments.of(
                    "length 8 with one symbol",
                    GeneratorSettings(length = 8, symbols = "-"),
                    setOf(Upper, Lower, Digits, Symbols),
                ),
                Arguments.of("lower and digits", GeneratorSettings(sets = setOf(Lower, Digits)), setOf(Lower, Digits)),
                Arguments.of("upper and symbols", GeneratorSettings(sets = setOf(Upper, Symbols)), setOf(Upper, Symbols)),
                Arguments.of("digits", GeneratorSettings(sets = setOf(Digits)), setOf(Digits)),
            )
    }
}
