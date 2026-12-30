package com.manga.translate

import com.manga.translate.model.BubbleLayoutMode
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Looper
import android.util.Size
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.DecodedReadingBitmap
import com.manga.translate.reader.FloatingTranslationView
import com.manga.translate.reader.ReadingBitmapCache
import com.manga.translate.reader.ReadingTiledBitmapDrawable
import com.manga.translate.reader.WebtoonReadingAdapter
import com.manga.translate.settings.SettingsStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class WebtoonDisplayUpdateTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `translation and presentation update the visible page during decode`() {
        val image = temporaryFolder.newFile("page.png")
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val oldBubble = BubbleTranslation.translated(1, RectF(10f, 10f, 80f, 80f), "Old", BubbleSource.MANUAL)
        val newBubble = oldBubble.withManualText("New")
        val oldTranslation = TranslationResult(image.name, 100, 100, listOf(oldBubble))
        val store = RuntimeEnvironment.getApplication().appContainer.translationStore
        store.save(image, oldTranslation)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val decodeStarted = CompletableDeferred<Unit>()
        val allowDecode = CompletableDeferred<Unit>()
        val bitmapCache = ReadingBitmapCache()
        val adapter = WebtoonReadingAdapter(scope, store::load, bitmapCache) { _, _, _, _ ->
            decodeStarted.complete(Unit)
            allowDecode.await()
            val decoded = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            DecodedReadingBitmap(ReadingTiledBitmapDrawable.single(decoded), decoded, 100, 100, 100, 100, false)
        }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get().apply { setTheme(R.style.Theme_MangaTranslator) }
        val list = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            itemAnimator = null
        }
        val settings = SettingsStore(activity).loadNormalBubbleRenderSettings()
        try {
            var boundsReady = false
            adapter.onDisplayStructureChanged = { boundsReady = true }
            adapter.submit(listOf(image), BubbleLayoutMode.VERTICAL, settings)
            await("image bounds") { boundsReady }
            list.adapter = adapter
            activity.setContentView(list)
            controller.visible()
            layout(list)
            val holder = requireNotNull(list.findViewHolderForAdapterPosition(0))
            val overlay = holder.itemView.findViewById<FloatingTranslationView>(R.id.reading_page_overlay)
            val overlayBubbles = overlay.javaClass.getDeclaredField("bubbles").apply { isAccessible = true }
            val overlaySettings = overlay.javaClass.getDeclaredField("bubbleRenderSettings").apply { isAccessible = true }

            await("old translation while decode is blocked") {
                decodeStarted.isCompleted &&
                    adapter.findBoundPageSnapshot(image.absolutePath)?.translation?.bubbles == listOf(oldBubble)
            }
            assertEquals(View.GONE, overlay.visibility)

            store.save(image, oldTranslation.copy(bubbles = listOf(newBubble)))
            val newSettings = settings.copy(opacityPercent = 47)
            adapter.notifyTranslationChanged(image.absolutePath)
            adapter.submit(listOf(image), BubbleLayoutMode.HORIZONTAL, newSettings)
            layout(list)
            await("new translation while decode is blocked") {
                adapter.findBoundPageSnapshot(image.absolutePath)?.translation?.bubbles == listOf(newBubble)
            }
            assertEquals(newSettings, overlaySettings.get(overlay))
            assertEquals(View.GONE, overlay.visibility)

            allowDecode.complete(Unit)
            await("translated overlay after decoding") { overlay.visibility == View.VISIBLE }
            assertSame(holder, list.findViewHolderForAdapterPosition(0))
            assertEquals(listOf(newBubble), overlayBubbles.get(overlay))
            assertEquals(newSettings, overlaySettings.get(overlay))
        } finally {
            list.adapter = null
            scope.cancel()
            bitmapCache.close()
            controller.pause().stop().destroy()
        }
    }

    private fun layout(list: RecyclerView) {
        val width = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
        list.measure(width, height)
        list.layout(0, 0, 320, 480)
    }

    private fun await(description: String, condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            looper.idle()
            if (condition()) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        fail("Timed out waiting for $description")
    }

    @Test fun `measuring a middle page preserves neighboring segments and page coordinates`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val adapter = WebtoonReadingAdapter(scope, { null }, ReadingBitmapCache())
        try {
            val images = (0..99).map { File("/pages/$it.jpg") }
            fun field(name: String) = adapter.javaClass.getDeclaredField(name).apply { isAccessible = true }
            field("items").set(adapter, images)
            val original = images.mapIndexed { index, image ->
                WebtoonReadingAdapter.WebtoonDisplayItem(image, index)
            }.toMutableList()
            field("displayItems").set(adapter, original)
            field("viewportWidth").setInt(adapter, 1000)
            @Suppress("UNCHECKED_CAST")
            val sizes = field("sourceSizeCache").get(adapter) as MutableMap<String, Size>
            sizes[images[50].absolutePath] = Size(1000, 6000)
            val before = original[49]
            val after = original[51]
            adapter.javaClass.getDeclaredMethod("rebuildDisplayRange", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(adapter, 50, 51)
            assertEquals(102, adapter.itemCount)
            assertEquals(50..52, adapter.adapterPositionRangeForImageIndex(50))
            assertSame(before, original[49])
            assertSame(after, original[53])
            assertEquals(51, adapter.imageIndexForAdapterPosition(53))
            val (position, offset) = adapter.positionForPageOffset(50, -3000)
            assertEquals(-3000, adapter.pageOffsetForPosition(position, offset))
        } finally { scope.cancel() }
    }
}
