package com.manga.translate

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import com.manga.translate.library.LibraryPageLoader
import java.io.File
import kotlin.system.measureNanoTime
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class ShelfIndexDeviceTest {
    @Test fun tenThousandImages() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shelf") == "Qingxu_API_35")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.appContainer
        val repository = app.libraryRepository
        val loader = LibraryPageLoader(repository, app.libraryPreferencesGateway, app.translationStore)
        val folder = checkNotNull(repository.createFolder("shelf-test-" + System.nanoTime()))
        try {
            repeat(10_000) { check(File(folder, "$it.jpg").createNewFile()) }
            val folders = listOf(folder)
            val preview = loader.buildFolderPreviewItems(folders)
            check(!preview.single().statsLoaded)
            val scan = measureNanoTime {
                check(repository.countImages(folder) == 10_000)
            }
            val build = measureNanoTime { check(loader.refreshShelf(preview).single().imageCount == 10_000) }
            val reads = List(11) {
                measureNanoTime {
                    val item = loader.buildFolderPreviewItems(folders).single()
                    check(item.statsLoaded && item.statusLoaded && item.imageCount == 10_000)
                }
            }.sorted()
            Log.i("ShelfTest", "10000 files, microseconds: scan=" + scan / 1000 +
                " build=" + build / 1000 + " previewMedian=" + reads[5] / 1000)
        } finally {
            check(repository.deleteFolder(folder))
        }
    }
}
