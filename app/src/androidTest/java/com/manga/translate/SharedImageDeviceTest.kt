package com.manga.translate

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.test.filters.SdkSuppress
import androidx.test.core.app.ActivityScenario
import com.manga.translate.app.MainActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import com.manga.translate.library.SharedImages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedImageDeviceTest {
    @SdkSuppress(minSdkVersion = 29)
    @Test fun shareLaunchThenSingleTopDeliveryAndRotation() {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        check(context.packageName.endsWith(".qa"))
        val repository = context.appContainer.libraryRepository
        val before = repository.listFolders().toSet()
        val base = "content://" + test.context.packageName + ".pdf-pipe/"
        val uris = ArrayList((1..3).map { Uri.parse(base + it + ".png") })
        fun share(action: String) = Intent(context, MainActivity::class.java).setAction(action)
            .setType("image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        fun await(label: String, condition: () -> Boolean) {
            repeat(100) {
                if (condition()) return
                SystemClock.sleep(100)
            }
            error(label)
        }
        fun chooseNew() {
            val label = context.getString(R.string.shared_new)
            await(label) {
                var clicked = false
                test.runOnMainSync {
                    val list = WindowInspector.getGlobalWindowViews().asReversed()
                        .filterIsInstance<ViewGroup>().asSequence().flatMap { it.descendants }.filterIsInstance<ListView>()
                        .firstOrNull { it.isShown && it.childCount > 0 && it.adapter.getItem(0) == label }
                    if (list != null) clicked = list.performItemClick(list.getChildAt(0), 0, list.adapter.getItemId(0))
                }
                clicked
            }
        }
        val send = share(Intent.ACTION_SEND_MULTIPLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        try {
            ActivityScenario.launch<MainActivity>(send).use { scenario ->
                chooseNew()
                await("three pages") { (repository.listFolders().toSet() - before).singleOrNull()?.let(repository::countImages) == 3 }
                scenario.recreate()
                lateinit var launched: MainActivity
                scenario.onActivity { activity ->
                    launched = activity
                    activity.startActivity(share(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first()))
                }
                try {
                    chooseNew()
                    await("one more page") {
                        (repository.listFolders().toSet() - before).map(repository::countImages).sorted() == listOf(1, 3)
                    }
                } finally {
                    // ActivityScenario matches lifecycle events by the original intent filter during close().
                    test.runOnMainSync { launched.intent = send.cloneFilter() }
                }
            }
        } finally {
            (repository.listFolders().toSet() - before).filter { it.name.startsWith(context.getString(R.string.shared_folder)) }
                .forEach(repository::deleteFolder)
        }
    }

    @Test fun threeImagesDeduplicateCancelAndRejectNonImage() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val repository = test.targetContext.appContainer.libraryRepository
        val base = "content://" + test.context.packageName + ".pdf-pipe/"
        val uris = (1..3).map { Uri.parse(base + it + ".png") }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris + uris.first()))
        intent.clipData = ClipData.newRawUri("one", uris.first())
        assertEquals(uris, SharedImages.collect(intent))
        val single = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uris.first())
        assertEquals(uris.take(1), SharedImages.collect(single))
        assertTrue(runCatching { SharedImages.collect(single.putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///tmp"))) }.isFailure)
        val before = repository.listFolders().toSet()
        val cancelled = runCatching {
            repository.receiveSharedImages(uris, "share-test") { _, _ -> throw CancellationException() }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertTrue(runCatching {
            repository.receiveSharedImages(uris + Uri.parse(base + "invalid.pdf"), "share-test") { _, _ -> null }
        }.isFailure)
        assertEquals(before, repository.listFolders().toSet())
        val (folder, count) = repository.receiveSharedImages(uris, "share-test") { _, _ -> null }
        try {
            assertEquals(3, count)
            assertEquals(0, repository.receiveSharedImages(uris, "share-test") { _, _ -> folder }.second)
            assertEquals(3, repository.listImages(folder).size)
        } finally {
            repository.deleteFolder(folder)
        }
        Unit
    }
}
