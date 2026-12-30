package com.manga.translate.library

import android.graphics.Bitmap
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExportPageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun continuationRendersWithOrWithoutCurrentTranslation() {
        val previous = folder.newFile("01.png")
        val image = folder.newFile("02.png")
        val bitmap = Bitmap.createBitmap(50, 80, Bitmap.Config.ARGB_8888)
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()

        val store = RuntimeEnvironment.getApplication().appContainer.translationStore
        val bubble = BubbleTranslation.translated(1, RectF(6f, 90f, 60f, 124f), "跨页")
        store.save(previous, TranslationResult(previous.name, 100, 100, listOf(bubble)))
        val page = ExportPage(image, previous)
        val projected = requireNotNull(page.loadTranslation(store)).bubbles.single()
        assertEquals("跨页", projected.text)
        assertEquals(RectF(3f, -5f, 30f, 12f), projected.rect)
        assertNull(store.load(image))
        assertNull(ExportPage(image, null).loadTranslation(store))

        val local = BubbleTranslation.translated(1, RectF(2f, 20f, 40f, 50f), "本页")
        store.save(image, TranslationResult(image.name, 50, 80, listOf(local)))
        assertEquals(listOf("本页", "跨页"), page.loadTranslation(store)?.bubbles?.map { it.text })
        assertEquals(listOf("本页"), store.load(image)?.bubbles?.map { it.text })
    }
}
