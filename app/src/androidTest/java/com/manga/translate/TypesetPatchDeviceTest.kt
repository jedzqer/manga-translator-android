package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.manga.translate.rendering.TypesetInk
import com.manga.translate.rendering.TypesetOverlays
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TypesetPatchDeviceTest {
    @Test
    fun patchDrawsOnlyInsideScaledPageRegion() {
        val bounds = TypesetOverlays.region(RectF(20f, 10f, 60f, 30f), 100, 50)
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val frame = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            frame.eraseColor(Color.WHITE)
            val patch = TypesetOverlays.Patch(bitmap, bounds, TypesetInk(Color.BLACK))
            patch.draw(Canvas(frame), RectF(10f, 5f, 60f, 30f))
            for (y in 0 until frame.height) {
                for (x in 0 until frame.width) {
                    val expected = if (x in 20 until 40 && y in 10 until 20) Color.BLUE else Color.WHITE
                    assertEquals("pixel ($x, $y)", expected, frame.getPixel(x, y))
                }
            }
        } finally {
            bitmap.recycle()
            frame.recycle()
        }
    }
}
