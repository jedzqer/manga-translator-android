package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Color
import com.manga.translate.rendering.typesetInk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class TypesetInkColorDeviceTest {
    @Test fun innerInkKeepsItsRoleEvenWhenTheOutlineHasMorePixels() {
        for ((fill, outline) in listOf(Color.WHITE to Color.BLACK, Color.BLACK to Color.WHITE,
            Color.CYAN to Color.MAGENTA)) {
            val source = Bitmap.createBitmap(40, 32, Bitmap.Config.ARGB_8888)
            val repaired = Bitmap.createBitmap(40, 32, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.GRAY)
            for (y in 4..27) for (x in 4..35) {
                repaired.setPixel(x, y, Color.GRAY)
                source.setPixel(x, y, if (y in 11..20 && x in 11..28) fill else outline)
            }
            val ink = typesetInk(source, repaired)
            assertEquals(fill, ink.fill)
            assertEquals(outline, ink.outline)
        }
    }

    @Test fun minorityAccentAndArtworkOutsideMaskDoNotOverrideMainInk() {
        for (main in listOf(Color.BLACK, Color.BLUE, Color.WHITE)) {
            val background = if (main == Color.WHITE) Color.BLACK else Color.WHITE
            val source = Bitmap.createBitmap(40, 1, Bitmap.Config.ARGB_8888)
            val repaired = Bitmap.createBitmap(40, 1, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.RED)
            for (x in 0..15) {
                repaired.setPixel(x, 0, background)
                source.setPixel(x, 0, when (x) {
                    in 0..5 -> main
                    6 -> Color.RED
                    else -> background
                })
            }
            assertEquals(main, typesetInk(source, repaired).fill)
        }
    }
}
