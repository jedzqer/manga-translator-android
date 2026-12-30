package com.manga.translate

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.platform.AppLogger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppLoggerTest {
    @Test fun crashAndSharedLegacyLogsAreSanitized() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        AppLogger.init(context)
        val secret = "sensitive-example"
        AppLogger.logFatal("Test", "Authorization: Bearer $secret", IllegalStateException("?key=$secret&count=2"))
        val file = AppLogger.listLogFiles().single { it.name == "crash_latest.log" }
        assertFalse(file.readText().contains(secret))
        file.appendText("[E] x-api-key: $secret")
        assertFalse(AppLogger.shareableLog(file).readText().contains(secret))
        java.util.zip.ZipFile(AppLogger.createErrorLogsArchive(context)!!).use { zip ->
            zip.entries().asSequence().forEach {
                assertFalse(zip.getInputStream(it).bufferedReader().readText().contains(secret))
            }
        }
    }

    @Test
    fun `fatal errors are immediately available with full stack even when repeated`() {
        AppLogger.init(ApplicationProvider.getApplicationContext())
        val error = IllegalStateException("fatal-test-cause")
        repeat(2) {
            AppLogger.logFatal("CrashTest", "fatal-test-message-$it", error)
            val snapshot = AppLogger.listLogFiles().single { it.name == "crash_latest.log" }.readText()
            assertTrue(snapshot.contains("fatal-test-message-$it"))
            assertTrue(snapshot.contains("IllegalStateException: fatal-test-cause"))
            assertTrue(snapshot.contains("AppLoggerTest"))
        }
        assertTrue(AppLogger.readLogs().contains("fatal-test-message-1"))
    }
}
