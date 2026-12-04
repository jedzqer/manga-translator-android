package com.manga.translate.rendering

import android.text.Layout
import java.lang.Character.UnicodeScript

/** Conventions follow the translated text, including dialogue loaded from older result files. */
internal enum class BubbleTypography(val hyphenation: Int) {
    IDEOGRAPHIC(Layout.HYPHENATION_FREQUENCY_NONE),
    KOREAN(Layout.HYPHENATION_FREQUENCY_NONE),
    WORD_SPACED(Layout.HYPHENATION_FREQUENCY_NORMAL);

    fun joinSoftBreak(before: Int, after: Int): String {
        if (this != IDEOGRAPHIC) return " "
        return if (isEastAsianText(before) && isEastAsianText(after)) "" else " "
    }

    companion object {
        const val SINGLE_COLUMN_SIZE_RATIO = 0.65f

        fun isTall(width: Int, height: Int) = height >= width * 2.5f

        fun forText(text: String): BubbleTypography {
            var ideographs = 0
            var hangul = 0
            var other = 0
            var offset = 0
            while (offset < text.length) {
                val cp = text.codePointAt(offset)
                if (Character.isLetter(cp)) {
                    when (UnicodeScript.of(cp)) {
                        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> ideographs++
                        UnicodeScript.HANGUL -> hangul++
                        UnicodeScript.COMMON, UnicodeScript.INHERITED -> Unit
                        else -> other++
                    }
                }
                offset += Character.charCount(cp)
            }
            return when {
                hangul > 0 && hangul >= ideographs && hangul >= other -> KOREAN
                ideographs > 0 && ideographs > other + hangul -> IDEOGRAPHIC
                else -> WORD_SPACED
            }
        }

        private fun isEastAsianText(cp: Int): Boolean = when (UnicodeScript.of(cp)) {
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> true
            else -> cp in 0x2014..0x2015 || cp in 0x2025..0x2026 || cp == 0x30FC ||
                cp in 0x3000..0x303F || cp in 0xFF01..0xFF60
        }
    }
}
