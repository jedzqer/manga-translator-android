package com.manga.translate

import android.content.Context
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.floating.ProjectionCaptureSession
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A real ImageReader with no producer provides a deterministic stream with no frames. */
@RunWith(RobolectricTestRunner::class)
class ProjectionCaptureSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val session = ProjectionCaptureSession(context) {}
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val main = shadowOf(Looper.getMainLooper())

    @Before fun setUp() {
        val reader = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2)
        ProjectionCaptureSession::class.java.getDeclaredField("imageReader").apply {
            isAccessible = true
            set(session, reader)
        }
    }

    @After fun tearDown() {
        session.release()
        scope.cancel()
    }

    @Test fun timeoutReleasesCaptureMutexForSequentialRequests() {
        var timeouts = 0
        val job = scope.launch {
            repeat(3) {
                if (session.captureCurrentScreen(timeoutMs = 40) == null) timeouts++
            }
        }
        main.idleFor(Duration.ofMillis(200))
        assertTrue(job.isCompleted)
        assertEquals(3, timeouts)
        assertEquals(ProjectionCaptureSession.State.READY, session.state)
    }

    @Test fun revokeCancelsWaitingRequestAndQueuedCaptureCannotResurrectIt() {
        val first = scope.async { session.captureCurrentScreen(timeoutMs = 500) }
        val queued = scope.async { session.captureCurrentScreen(timeoutMs = 500) }
        main.idle()
        assertEquals(ProjectionCaptureSession.State.CAPTURING, session.state)
        session.release()
        main.idleFor(Duration.ofMillis(600))
        assertTrue(first.isCancelled)
        assertTrue(queued.isCompleted)
        assertFalse(session.isReady())
        assertEquals(ProjectionCaptureSession.State.CLOSED, session.state)
    }

    @Test fun revocationDuringOverlayHideRejectsFrame() {
        var resultReturned = false
        val capture = scope.launch {
            val result = session.captureCurrentScreen(requireFreshFrame = true, prepareFreshFrame = session::release)
            resultReturned = result == null
        }
        main.idle()
        assertTrue(capture.isCompleted)
        assertTrue(resultReturned)
        assertFalse(session.isReady())
    }
}
