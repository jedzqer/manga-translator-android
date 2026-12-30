package com.manga.translate.floating

import com.manga.translate.platform.setScrollableMessage
import com.manga.translate.network.executeWithModelResponseRetries

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import com.manga.translate.R
import com.manga.translate.detection.PageRegion
import com.manga.translate.detection.detectWithinInsets
import com.manga.translate.detection.PageRegionDetector
import com.manga.translate.detection.mapPageLineRectsToCrop
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.FloatingBallGestureAction
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.model.TranslationResult
import com.manga.translate.model.textOrThrow
import com.manga.translate.ocr.OcrCapabilities
import com.manga.translate.ocr.OcrRoute
import com.manga.translate.ocr.languageHint
import com.manga.translate.network.LlmErrorCode
import com.manga.translate.network.LlmRequestException
import com.manga.translate.network.LlmResponseException
import com.manga.translate.platform.AppLogger
import com.manga.translate.platform.ErrorDialogFormatter
import com.manga.translate.platform.createAlertDialogBuilder
import com.manga.translate.platform.createWithScrollableMessage
import com.manga.translate.platform.showModelErrorDialog
import com.manga.translate.translation.detectVlWithinInsets
import com.manga.translate.translation.ImageUploadApproval
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class FloatingBallOverlayService : Service() {
    private class FloatingBallView(context: android.content.Context) : AppCompatImageView(context) {
        var onPerformClick: (() -> Unit)? = null

        override fun performClick(): Boolean {
            onPerformClick?.invoke()
            return super.performClick()
        }
    }

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private val appContainer by lazy(LazyThreadSafetyMode.NONE) { applicationContext.appContainer }
    private val settingsStore by lazy(LazyThreadSafetyMode.NONE) { appContainer.settingsStore }
    private val floatingTranslationCacheStore by lazy(LazyThreadSafetyMode.NONE) {
        appContainer.floatingTranslationCacheStore
    }
    private val emptyBubbleCoordinator by lazy(LazyThreadSafetyMode.NONE) {
        appContainer.createFloatingEmptyBubbleCoordinator()
    }
    private val floatingBubbleTranslationCoordinator by lazy(LazyThreadSafetyMode.NONE) {
        appContainer.createFloatingBubbleTranslationCoordinator()
    }
    private val bubbleTextRecognizer by lazy(LazyThreadSafetyMode.NONE) {
        appContainer.bubbleTextRecognizer
    }
    private val llmClient by lazy(LazyThreadSafetyMode.NONE) { appContainer.llmClient }
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: FloatingWindowController
    private val captureTranslationSession = FloatingCaptureTranslationSession()
    private var destroyed = false
    private var controllerRoot: LinearLayout? = null
    private var controllerLayoutParams: WindowManager.LayoutParams? = null
    private var controllerPanelWindow: FloatingControllerPanel? = null
    private val controllerThemeContext by lazy { createFloatingControllerContext(this, settingsStore) }
    private var controllerMenuPanel: LinearLayout? = null
    private var controllerBallView: View? = null
    private var detectionOverlayView: FloatingDetectionOverlayView? = null
    private var detectionLayoutParams: WindowManager.LayoutParams? = null
    private val screenTapDetector: FloatingScreenTapDetector by lazy {
        FloatingScreenTapDetector(
            handler = mainHandler,
            touchSlopPx = 3f * resources.displayMetrics.density,
            doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
            longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong(),
            actions = {
                val settings = settingsStore.loadFloatingTranslateApiSettings()
                FloatingTapActions(
                    single = settings.singleTapAction,
                    double = settings.doubleTapAction,
                    triple = settings.tripleTapAction,
                    longPress = settings.longPressAction
                )
            },
            onAction = { action ->
                val menuPanel = controllerMenuPanel
                if (action == FloatingBallGestureAction.CLEAR_SCREEN && menuPanel != null) {
                    performFloatingBallGestureAction(action, menuPanel)
                }
            }
        )
    }
    private val recognitionCaptureMutex = Mutex()
    private val screenCaptureSession by lazy {
        ProjectionCaptureSession(applicationContext) {
            if (!destroyed) {
                clearCurrentSession()
                extrasDialog?.dismiss()
                history.clear()
                releaseProjection()
                Toast.makeText(
                    this@FloatingBallOverlayService,
                    R.string.floating_capture_not_ready,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    private var pageRegionDetector: PageRegionDetector? = null
    private val displayManager by lazy(LazyThreadSafetyMode.NONE) {
        getSystemService(DisplayManager::class.java)
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                handleDisplayMetricsChange()
            }
        }
    }
    @Volatile
    private var lastKnownDisplayMetrics: DisplayMetrics? = null
    private var detectJob: Job?
        get() = captureTranslationSession.job
        set(value) { captureTranslationSession.job = value }
    private var editModeToggleButton: AppCompatButton? = null
    private var swipeTranslateButton: AppCompatButton? = null
    private var addBubbleButton: AppCompatButton? = null
    private var confirmEditButton: AppCompatButton? = null
    private var cancelEditButton: AppCompatButton? = null
    private var progressStatusView: TextView? = null
    private var currentSession: TranslationResult?
        get() = captureTranslationSession.result
        set(value) { captureTranslationSession.result = value }
    private val bitmapController get() = captureTranslationSession.bitmaps
    private val editConfirmCoordinator by lazy(LazyThreadSafetyMode.NONE) {
        EditConfirmCoordinator(
            emptyBubbleCoordinator = emptyBubbleCoordinator,
            settingsStore = settingsStore,
            localModelMemoryManager = appContainer.localModelMemoryManager,
            retryCount = FLOATING_TRANSLATE_RETRY_COUNT,
            floatPromptAsset = FLOAT_PROMPT_ASSET,
            floatVlPromptAsset = FLOAT_VL_PROMPT_ASSET,
            maxVlConcurrency = MAX_FLOATING_TASK_CONCURRENCY
        )
    }
    private var autoCloseCheckJob: Job? = null
    private var blankBubbleErrorDialog: AlertDialog? = null
    private var translationRegionDialog: android.app.Dialog? = null
    private var localModelReleaseCallback: AutoCloseable? = null
    private val history = FloatingHistory()
    @Volatile private var approvedRoute: OcrRoute? = null
    private var approvedImages: ImageUploadApproval? = null

    private fun imageApproval(route: OcrRoute?, manual: Boolean = false): ImageUploadApproval {
        val settings = settingsStore.loadResolvedOcrApiSettings()
        val model = if (route == OcrRoute.VL) settingsStore.visualTranslationModel() else null
        return ImageUploadApproval.captureFloating(settings, model, manual)
    }
    private var hintOffered = false
    private var sessionLanguage: TranslationLanguage? = null

    private fun offerLanguageHint(language: TranslationLanguage, bubbles: List<BubbleTranslation>) {
        if (hintOffered || extrasDialog != null || !unlocked()) return
        val hint = languageHint(bubbles.asSequence().map { it.originalText }, language) ?: return
        hintOffered = true
        stopObservation()
        val builder = createAlertDialogBuilder(this).setTitle(R.string.fx_language)
            .setMessage(hint.message(this))
        if (hint.language != null) builder.setNegativeButton(android.R.string.cancel, null)
        showExtras(builder.setPositiveButton(android.R.string.ok) { _, _ ->
            hint.language?.let(::selectLanguage)
        })
    }

    private var extrasDialog: AlertDialog? = null
    private var originalButton: AppCompatButton? = null
    private var autoButton: AppCompatButton? = null
    private var observer: Job? = null
    private var autoRequest: Job? = null
    private var restoring: Job? = null
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            stopObservation()
            extrasDialog?.dismiss()
            if (showingOriginal) clearCurrentSession()
        }
    }

    private val showingOriginal get() = detectionOverlayView?.showOriginal == true

    private fun selectedRegion(): FloatingRegion {
        val settings = settingsStore.loadFloatingTranslateApiSettings()
        val (left, right) = settingsStore.loadFloatingDetectionHorizontalInsets()
        return FloatingRegion(left, settings.detectionTopInsetPercent, right, settings.detectionBottomInsetPercent)
    }

    private fun unlocked() = getSystemService<android.os.PowerManager>()?.isInteractive == true &&
        getSystemService<android.app.KeyguardManager>()?.isKeyguardLocked == false

    private fun canObserve() = !destroyed && unlocked() && screenCaptureSession.isReady() &&
        !editConfirmCoordinator.isEditing && !showingOriginal && translationRegionDialog == null &&
        blankBubbleErrorDialog == null && extrasDialog == null && canDrawOverlays()

    private suspend fun cleanSample(region: FloatingRegion): IntArray? {
        val frame = captureRecognitionScreen() ?: run {
            if (screenCaptureSession.isReady()) {
                Toast.makeText(this, R.string.fx_no_frame, Toast.LENGTH_LONG).show()
            }
            return null
        }
        return try {
            region.sample(frame)
        } finally {
            bitmapController.releaseBitmap(frame)
        }
    }

    private fun toggleOriginal() {
        val session = currentSession ?: return
        if (detectJob != null || restoring != null) return
        stopObservation()
        stopAutoCloseDetection()
        if (!showingOriginal) {
            detectionOverlayView?.showOriginal = true
            updateEditButtons()
            return
        }
        val region = selectedRegion()
        val expected = bitmapController.sessionBitmap?.let(region::sample) ?: return
        restoring = scope.launch {
            try {
                val current = if (unlocked()) cleanSample(region) else null
                if (currentSession !== session) return@launch
                if (current == null || !expected.matchesScreen(current) || !unlocked()) {
                    clearCurrentSession()
                    return@launch
                }
                detectionOverlayView?.showOriginal = false
                updateEditButtons()
                updateAutoCloseDetectionState()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (currentSession === session) clearCurrentSession()
            } finally {
                if (restoring === currentCoroutineContext()[Job]) restoring = null
            }
        }
    }

    private fun stopObservation() {
        observer?.cancel()
        observer = null
        if (autoRequest != null && detectJob === autoRequest) {
            advanceDetectionGeneration()
            hideProgressStatusRunnable.run()
        }
        autoRequest = null
        autoButton?.setText(R.string.fx_auto)
        if (!destroyed) updateAutoCloseDetectionState()
    }

    private fun startObservation() {
        if (!canObserve() || detectJob != null || observer != null) return
        val region = selectedRegion()
        val gate = SettledPageGate(bitmapController.sessionBitmap?.let(region::sample))
        stopAutoCloseDetection()
        autoButton?.setText(R.string.fx_stop)
        observer = scope.launch {
            val overlay = OverlaySampleCache()
            suspend fun rawSample(): IntArray? {
                val frame = screenCaptureSession.captureCurrentScreen(timeoutMs = 500) ?: return null
                return try { region.sample(frame) } finally { bitmapController.releaseBitmap(frame) }
            }
            try {
                while (canObserve() && selectedRegion() == region) {
                    delay(900)
                    if (!canObserve()) break
                    if (controllerMenuPanel?.isVisible == true || detectJob != null) {
                        gate.resetCandidate()
                        continue
                    }
                    // A raw frame can only skip work. Never use it for submission or stability.
                    if (overlay.needsRawFrame(android.os.SystemClock.elapsedRealtime()) &&
                        overlay.canSkip(rawSample(), android.os.SystemClock.elapsedRealtime())) continue
                    overlay.clear()
                    if (!canObserve() || selectedRegion() != region) break
                    val sample = cleanSample(region) ?: break
                    if (!canObserve() || controllerMenuPanel?.isVisible == true) continue
                    if (!gate.changed(sample)) {
                        gate.resetCandidate()
                        // Cache a visual baseline including the overlay to avoid blinking on static pages.
                        delay(300)
                        if (!canObserve() || selectedRegion() != region) break
                        val raw = rawSample() ?: continue
                        if (!canObserve() || controllerMenuPanel?.isVisible == true) continue
                        // A page turn between clean capture and overlay restoration invalidates the baseline.
                        val after = cleanSample(region) ?: break
                        overlay.verify(sample, raw, after, android.os.SystemClock.elapsedRealtime())
                        continue
                    }
                    if (currentSession != null) clearCurrentSession(keepObserving = true)
                    if (!gate.ready(sample, android.os.SystemClock.elapsedRealtime())) continue
                    if (!canObserve() || selectedRegion() != region) break
                    runTextDetection(sample)
                    autoRequest = detectJob
                    autoRequest?.join()
                    autoRequest = null
                    if (blankBubbleErrorDialog != null) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showProgressStatus(R.string.floating_capture_not_ready, autoHide = true)
            } finally {
                if (observer === currentCoroutineContext()[Job]) stopObservation()
            }
        }
    }

    private fun showExtras(builder: AlertDialog.Builder) {
        extrasDialog?.dismiss()
        val dialog = builder.create()
        extrasDialog = dialog
        dialog.window?.apply {
            setType(if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE)
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.setOnDismissListener { if (extrasDialog === dialog) extrasDialog = null }
        dialog.show()
    }

    private fun showHistory() {
        val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM)
        val records = history.recent().joinToString("\n\n") {
            format.format(java.util.Date(it.timestamp)) + "\n" + it.text
        }
        showExtras(createAlertDialogBuilder(this).setTitle(R.string.fx_history)
            .setMessage(records.ifEmpty { getString(R.string.fx_empty) })
            .setNeutralButton(R.string.fx_clear) { _, _ -> history.clear() }
            .setPositiveButton(android.R.string.ok, null))
    }

    private fun selectLanguage(language: TranslationLanguage) {
        val vl = settingsStore.loadFloatingTranslateApiSettings().useVlDirectTranslate
        val ocr = settingsStore.loadResolvedOcrApiSettings()
        val model = settingsStore.visualTranslationModel()
        val route = OcrCapabilities(ocr, model != null).route(language, vl)
        fun applyLanguage() {
            approvedRoute = route
            approvedImages = ImageUploadApproval.captureFloating(ocr, model.takeIf { route == OcrRoute.VL })
            activeTranslationLanguage = language
        }
        if (route.available && !route.uploads) {
            applyLanguage()
            return
        }
        val builder = createAlertDialogBuilder(this).setTitle(language.displayName(this))
            .setMessage(route.label)
        if (route.available) {
            builder.setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> applyLanguage() }
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        showExtras(builder)
    }

    private fun showLanguageOptions() {
        val options = TranslationLanguage.entries
        showExtras(createAlertDialogBuilder(this).setTitle(R.string.fx_language)
            .setSingleChoiceItems(options.map { it.displayName(this) }.toTypedArray(),
                options.indexOf(currentTranslationLanguage())) { dialog, index ->
                dialog.dismiss()
                selectLanguage(options[index])
            }
            .setNegativeButton(android.R.string.cancel, null))
    }

    private var languageButton: AppCompatButton? = null
    private var activeTranslationLanguage: TranslationLanguage? = null
    private val hideProgressStatusRunnable = Runnable {
        progressStatusView?.visibility = View.GONE
        updateControllerPanel()
    }
    private val autoCloseCheckRunnable = object : Runnable {
        override fun run() {
            if (!shouldRunAutoCloseDetection()) return
            if (autoCloseCheckJob?.isActive == true) {
                mainHandler.postDelayed(this, AUTO_CLOSE_SCREEN_CHECK_INTERVAL_MS)
                return
            }
            autoCloseCheckJob = scope.launch(Dispatchers.Default) {
                try {
                    val changed = detectScreenChangeAgainstReference()
                    withContext(Dispatchers.Main) {
                        if (changed) {
                            AppLogger.log("FloatingOCR", "Auto close triggered by screen change")
                            clearCurrentSession()
                        } else {
                            scheduleNextAutoCloseCheck()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.log("FloatingOCR", "Auto close screen check failed", e)
                    withContext(Dispatchers.Main) {
                        scheduleNextAutoCloseCheck()
                    }
                }
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        androidx.core.content.ContextCompat.registerReceiver(this, screenOff,
            android.content.IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            settingsStore.settingsVersion.collect {
                detectionOverlayView?.setFloatingBubbleRenderSettings(settingsStore.loadFloatingBubbleRenderSettings())
                refreshDetectionOverlayTouchability()
            }
        }
        displayManager.registerDisplayListener(displayListener, mainHandler)
        localModelReleaseCallback = appContainer.localModelMemoryManager.registerReleaseCallback {
            pageRegionDetector?.releaseLoadedDetectors()
            pageRegionDetector = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppLogger.log("FloatingOCR", "Service onStartCommand action=${intent?.action ?: "null"}")
        if (intent?.action == ACTION_STOP) {
            AppLogger.log("FloatingOCR", "Received stop action")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!canDrawOverlays()) {
            AppLogger.log("FloatingOCR", "Overlay permission missing, stop service")
            stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action
        if (action != ACTION_START && !screenCaptureSession.isReady()) {
            AppLogger.log("FloatingOCR", "Reject sticky restart without projection state")
            stopSelf()
            return START_NOT_STICKY
        }
        ensureForeground()
        ensureWindowManager()
        if (detectionOverlayView == null) {
            showDetectionOverlay()
        }
        if (controllerRoot == null) {
            showControllerOverlay()
        }
        if (action == ACTION_START) {
            clearCurrentSession()
            hintOffered = false
            extrasDialog?.dismiss()
            history.clear()
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
            val data = intent.getParcelableIntentExtraCompat(EXTRA_RESULT_DATA)
            activeTranslationLanguage = intent.getStringExtra(EXTRA_LANGUAGE)?.let {
                TranslationLanguage.fromPref(it)
            } ?: TranslationLanguage.resolveForOcr(
                TranslationLanguage.JA_TO_ZH,
                settingsStore.loadOcrApiSettings().useLocalOcr
            )
            approvedRoute = OcrRoute.entries.find { it.name == intent.getStringExtra(EXTRA_OCR_ROUTE) }
            approvedImages = imageApproval(approvedRoute)
            if (resultCode != Int.MIN_VALUE && data != null) {
                AppLogger.log("FloatingOCR", "Prepare projection from start intent")
                prepareProjection(resultCode, data)
            } else {
                AppLogger.log("FloatingOCR", "Start intent missing projection extras")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        unregisterReceiver(screenOff)
        stopObservation()
        extrasDialog?.dismiss()
        history.clear()
        captureTranslationSession.close()
        if (this::windowManager.isInitialized) windowManager.close()
        translationRegionDialog?.dismiss()
        translationRegionDialog = null
        displayManager.unregisterDisplayListener(displayListener)
        detectJob?.cancel()
        autoCloseCheckJob?.cancel()
        mainHandler.removeCallbacks(autoCloseCheckRunnable)
        mainHandler.removeCallbacks(hideProgressStatusRunnable)
        blankBubbleErrorDialog?.dismiss()
        blankBubbleErrorDialog = null
        localModelReleaseCallback?.close()
        localModelReleaseCallback = null
        clearCurrentSession()
        releaseProjection()
        removeOverlay()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private suspend fun recognizeFloatingBubbleText(
        crop: Bitmap,
        language: TranslationLanguage,
        bubbleSource: BubbleSource,
        detectedLineRects: List<RectF>? = null
    ): String = withContext(Dispatchers.Default) {
        val ocrSettings = settingsStore.loadOcrApiSettings()
        check(!ocrSettings.useLocalOcr || language.supportsLocalOcr())
        val resolvedLanguage = language
        bubbleTextRecognizer.recognizeCrop(
            crop = crop,
            language = resolvedLanguage,
            useLocalOcr = ocrSettings.useLocalOcr && resolvedLanguage.supportsLocalOcr(),
            logTag = "FloatingOCR",
            bubbleSource = bubbleSource,
            detectedLineRects = detectedLineRects
        ).textOrThrow()
    }

    private fun currentTranslationLanguage(): TranslationLanguage {
        return activeTranslationLanguage ?: TranslationLanguage.resolveForOcr(
            TranslationLanguage.JA_TO_ZH,
            settingsStore.loadOcrApiSettings().useLocalOcr
        )
    }

    private fun advanceDetectionGeneration(): Long {
        editConfirmCoordinator.acknowledgeConfirmEnded()
        return captureTranslationSession.advance()
    }

    private fun isDetectionGenerationCurrent(generation: Long): Boolean {
        return captureTranslationSession.isCurrent(generation)
    }

    private suspend fun runOnMainForDetectionGeneration(
        generation: Long,
        block: () -> Unit
    ) {
        withContext(Dispatchers.Main) {
            if (isDetectionGenerationCurrent(generation)) {
                block()
            }
        }
    }

    private fun canDrawOverlays(): Boolean {
        return Settings.canDrawOverlays(this)
    }

    private fun ensureForeground() {
        val manager = getSystemService<NotificationManager>() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.floating_service_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.floating_service_title))
            .setContentText(getString(R.string.floating_service_message))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showControllerOverlay() {
        ensureWindowManager()
        val density = resources.displayMetrics.density
        val ballSize = (56f * density).toInt()
        val margin = (8f * density).toInt()
        val menuButtonWidth = (132f * density).toInt()
        val screenWidth = resources.displayMetrics.widthPixels

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val panelRoot = LinearLayout(controllerThemeContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        val progressView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(
                (10f * density).toInt(),
                (6f * density).toInt(),
                (10f * density).toInt(),
                (6f * density).toInt()
            )
            background = GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(0xCC1B1B1B.toInt())
                setStroke((1f * density).toInt(), 0x44FFFFFF)
            }
            visibility = View.GONE
        }
        val floatingBall = FloatingBallView(controllerThemeContext).apply {
            isClickable = true
            isFocusable = true
            setImageResource(R.drawable.ic_selection_translate)
            setBackgroundResource(R.drawable.bg_floating_button)
            com.manga.translate.theming.CustomThemeUiApplier.apply(this)
            imageTintList = android.content.res.ColorStateList.valueOf(
                floatingControllerButtonTextColor(context, settingsStore))
            setPadding(
                (14f * density).toInt(),
                (14f * density).toInt(),
                (16f * density).toInt(),
                (16f * density).toInt()
            )
            contentDescription = getString(R.string.floating_service_message)
        }

        panelRoot.addView(
            progressView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4f * density).toInt()
            }
        )
        val menuPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        val editButton = createMenuButton().apply {
            setOnClickListener { toggleEditMode() }
        }
        val swipeTranslateMenuButton = createMenuButton().apply {
            text = getString(R.string.overlay_swipe_translate_button)
            setOnClickListener {
                controllerMenuPanel?.let { setMenuVisibility(it, false) }
                startSwipeTranslateMode()
            }
        }
        val addButton = createMenuButton().apply {
            text = getString(R.string.overlay_add_bubble_button)
            setOnClickListener { toggleCreateBubbleMode() }
        }
        val confirmButton = createMenuButton().apply {
            text = getString(R.string.overlay_confirm_button)
            setOnClickListener {
                controllerMenuPanel?.let { setMenuVisibility(it, false) }
                confirmEditSession()
            }
        }
        val cancelButton = createMenuButton().apply {
            text = getString(R.string.overlay_cancel_button)
            setOnClickListener {
                controllerMenuPanel?.let { setMenuVisibility(it, false) }
                cancelEditSession()
            }
        }
        val exitButton = createMenuButton().apply {
            text = getString(R.string.overlay_exit_button)
            setOnClickListener { stopSelf() }
        }
        fun extraButton(label: Int, action: () -> Unit) = createMenuButton().apply {
            setText(label)
            setOnClickListener {
                setMenuVisibility(menuPanel, false)
                action()
            }
            menuPanel.addView(this, createMenuButtonLayoutParams(topMargin = 4f * density))
        }
        originalButton = extraButton(R.string.fx_original, ::toggleOriginal)
        autoButton = extraButton(R.string.fx_auto) {
            if (observer != null) {
                stopObservation()
            } else if (canObserve() && detectJob == null) {
                showExtras(createAlertDialogBuilder(this).setTitle(R.string.fx_auto)
                    .setMessage(R.string.fx_warning)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { dialog, _ ->
                        dialog.dismiss()
                        mainHandler.post { startObservation() }
                    })
            }
        }
        extraButton(R.string.fx_history) {
            stopObservation()
            showHistory()
        }
        extraButton(R.string.fx_language) {
            stopObservation()
            if (!editConfirmCoordinator.isEditing && detectJob == null) showLanguageOptions()
        }.also { languageButton = it }
        editModeToggleButton = editButton
        swipeTranslateButton = swipeTranslateMenuButton
        addBubbleButton = addButton
        confirmEditButton = confirmButton
        cancelEditButton = cancelButton
        updateEditModeToggleButton()
        updateEditButtons()
        menuPanel.addView(
            editButton,
            createMenuButtonLayoutParams()
        )
        menuPanel.addView(
            swipeTranslateMenuButton,
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            addButton,
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            confirmButton,
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            cancelButton,
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            createMenuButton().apply {
                text = getString(R.string.floating_detection_region_title)
                setOnClickListener {
                    setMenuVisibility(menuPanel, false)
                    showTranslationRegionDialog()
                }
            },
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            createMenuButton().apply {
                fun refreshLabel() {
                    text = getString(if (settingsStore.loadFloatingOnlyRecognizeBubbles())
                        R.string.floating_only_bubbles_on else R.string.floating_only_bubbles_off)
                }
                refreshLabel()
                setOnClickListener {
                    settingsStore.saveFloatingOnlyRecognizeBubbles(!settingsStore.loadFloatingOnlyRecognizeBubbles())
                    refreshLabel()
                }
            },
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )
        menuPanel.addView(
            exitButton,
            createMenuButtonLayoutParams(topMargin = 4f * density)
        )

        val menuScroll = object : android.widget.ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (resources.displayMetrics.heightPixels * 0.6f).toInt()
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    limit
                } else {
                    minOf(limit, View.MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(menuPanel, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        panelRoot.addView(
            menuScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4f * density).toInt()
            }
        )
        root.addView(
            floatingBall,
            LinearLayout.LayoutParams(ballSize, ballSize)
        )

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (screenWidth - ballSize - margin).coerceAtLeast(0)
            y = (180f * density).toInt()
        }

        attachBallGesture(floatingBall, menuPanel, params)
        windowManager.addView(root, params)
        AppLogger.log("FloatingOCR", "Controller overlay added")
        controllerRoot = root
        controllerLayoutParams = params
        controllerMenuPanel = menuPanel
        controllerBallView = floatingBall
        progressStatusView = progressView
        controllerPanelWindow = FloatingControllerPanel(
            windowManager, root, panelRoot, params, menuButtonWidth
        )
        root.viewTreeObserver.addOnGlobalLayoutListener { updateControllerPanel() }
    }

    private fun updateControllerPanel() {
        controllerPanelWindow?.update(
            controllerMenuPanel?.isVisible == true || progressStatusView?.isVisible == true
        )
    }

    private fun showDetectionOverlay() {
        ensureWindowManager()
        val overlay = FloatingDetectionOverlayView(this)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val policy = resolveDetectionWindowPolicy()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            buildDetectionFlags(policy),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = policy.alpha
        }
        overlay.setFloatingBubbleRenderSettings(settingsStore.loadFloatingBubbleRenderSettings())
        overlay.setEditMode(editConfirmCoordinator.isEditing)
        overlay.setCreateBubbleMode(editConfirmCoordinator.createBubbleModeEnabled)
        overlay.onBubblesChanged = { bubbles ->
            val session = currentSession
            if (session != null) {
                currentSession = session.copy(bubbles = bubbles)
            }
        }
        overlay.onBubbleDelete = { bubbleId ->
            val session = currentSession
            if (session != null) {
                currentSession = session.copy(bubbles = session.bubbles.filterNot { it.id == bubbleId })
                syncOverlaySession()
            }
        }
        overlay.onManualBubbleCreated = { rect ->
            appendManualBubble(rect)
        }
        overlay.onEditDirtyChanged = { dirty ->
            editConfirmCoordinator.setDirty(dirty)
            updateEditButtons()
        }
        overlay.onCreateBubbleTouchActiveChanged = { active ->
            setFloatingBallHidden(active)
        }
        windowManager.addView(overlay, params)
        AppLogger.log("FloatingOCR", "Detection overlay added")
        detectionOverlayView = overlay
        detectionLayoutParams = params
        syncOverlaySession()
    }

    private fun ensureWindowManager() {
        if (!this::windowManager.isInitialized) {
            windowManager = FloatingWindowController(getSystemService(WINDOW_SERVICE) as WindowManager)
        }
    }

    private fun resolveDetectionWindowPolicy(): DetectionOverlayWindowPolicy {
        return DetectionOverlayWindowPolicy.resolve(
            mode = settingsStore.loadFloatingTranslateApiSettings().effectiveOverlayMode(),
            isEditing = editConfirmCoordinator.isEditing,
            hasBubbles = currentSession?.bubbles?.isNotEmpty() == true
        )
    }

    private fun buildDetectionFlags(policy: DetectionOverlayWindowPolicy): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!policy.touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun showProgressStatus(messageResId: Int, autoHide: Boolean = false) {
        showProgressStatus(getString(messageResId), autoHide)
    }

    private fun showProgressStatus(message: String, autoHide: Boolean = false) {
        val statusView = progressStatusView ?: return
        mainHandler.removeCallbacks(hideProgressStatusRunnable)
        statusView.text = message
        statusView.visibility = View.VISIBLE
        updateControllerPanel()
        if (autoHide) {
            mainHandler.postDelayed(hideProgressStatusRunnable, FLOATING_PROGRESS_HIDE_DELAY_MS)
        }
    }

    private fun setFloatingBallHidden(hidden: Boolean) {
        controllerBallView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (hidden) {
            controllerMenuPanel?.visibility = View.GONE
        }
        updateControllerPanel()
    }

    private fun ensureControllerOnTop() {
        val root = controllerRoot ?: return
        val params = controllerLayoutParams ?: return
        try {
            controllerPanelWindow?.detach()
            windowManager.removeView(root)
            windowManager.addView(root, params)
            updateControllerPanel()
        } catch (e: Exception) {
            AppLogger.log("FloatingOCR", "ensureControllerOnTop failed", e)
        }
    }

    private fun updateEditModeToggleButton() {
        editModeToggleButton?.text = getString(
            R.string.overlay_edit_mode_option_format,
            if (editConfirmCoordinator.isEditing) getString(R.string.common_on) else getString(R.string.common_off)
        )
    }

    private fun updateEditButtons() {
        val isEditing = editConfirmCoordinator.isEditing
        originalButton?.isVisible = currentSession != null && detectJob == null
        originalButton?.setText(if (showingOriginal) R.string.fx_translation else R.string.fx_original)
        autoButton?.isVisible = observer != null || (!isEditing && !showingOriginal && detectJob == null)
        languageButton?.isVisible = !isEditing && !showingOriginal && detectJob == null
        editModeToggleButton?.isVisible = !showingOriginal
        swipeTranslateButton?.visibility = if (isEditing) View.GONE else View.VISIBLE
        addBubbleButton?.visibility = if (isEditing) View.VISIBLE else View.GONE
        confirmEditButton?.visibility = if (isEditing) View.VISIBLE else View.GONE
        cancelEditButton?.visibility = if (isEditing) View.VISIBLE else View.GONE
        if (showingOriginal) {
            addBubbleButton?.isVisible = false
            confirmEditButton?.isVisible = false
            cancelEditButton?.isVisible = false
        }
        addBubbleButton?.isEnabled = isEditing && currentSession != null
        confirmEditButton?.isEnabled = isEditing && currentSession != null
        cancelEditButton?.isEnabled = isEditing
        addBubbleButton?.alpha = if (addBubbleButton?.isEnabled == true) 1f else 0.5f
        confirmEditButton?.alpha = if (confirmEditButton?.isEnabled == true) 1f else 0.5f
        cancelEditButton?.alpha = if (cancelEditButton?.isEnabled == true) 1f else 0.5f
        addBubbleButton?.text = if (editConfirmCoordinator.createBubbleModeEnabled) {
            getString(R.string.overlay_add_bubble_mode_active)
        } else {
            getString(R.string.overlay_add_bubble_button)
        }
        updateControllerPanel()
    }

    private fun updateFloatingBallPressedState(
        target: FloatingBallView,
        pressed: Boolean
    ) {
        target.isPressed = pressed
    }

    private fun createMenuButton(): AppCompatButton {
        val density = resources.displayMetrics.density
        return AppCompatButton(
            ContextThemeWrapper(controllerThemeContext, R.style.Widget_MangaTranslator_DialogActionButton)
        ).apply {
            gravity = Gravity.CENTER
            elevation = 0f
            stateListAnimator = null
            minimumWidth = 0
            minWidth = 0
            minimumHeight = (40f * density).toInt()
            minHeight = minimumHeight
            textSize = 12f
            isAllCaps = false
            setPadding((8f * density).toInt(), (6f * density).toInt(),
                (8f * density).toInt(), (6f * density).toInt())
            setBackgroundResource(R.drawable.bg_floating_button)
            com.manga.translate.theming.CustomThemeUiApplier.apply(this)
            setTextColor(floatingControllerButtonTextColor(context, settingsStore))
        }
    }

    private fun createMenuButtonLayoutParams(
        topMargin: Float = 0f
    ): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            this.topMargin = topMargin.toInt()
        }
    }

    private fun toggleEditMode() {
        if (editConfirmCoordinator.isEditing) {
            cancelEditSession()
            controllerMenuPanel?.let { setMenuVisibility(it, false) }
            return
        }
        if (!enterEditMode()) {
            Toast.makeText(this, R.string.overlay_edit_requires_detection, Toast.LENGTH_SHORT).show()
        }
    }

    private fun enterEditMode(showToast: Boolean = true): Boolean {
        val session = currentSession ?: return false
        stopObservation()
        editConfirmCoordinator.beginEdit(session)
        setFloatingBallHidden(false)
        detectionOverlayView?.setEditMode(true)
        detectionOverlayView?.setCreateBubbleMode(false)
        refreshDetectionOverlayTouchability()
        updateAutoCloseDetectionState()
        updateEditModeToggleButton()
        updateEditButtons()
        if (showToast) {
            Toast.makeText(this, R.string.overlay_edit_mode_enabled, Toast.LENGTH_SHORT).show()
        }
        return true
    }

    /** Hide all of our content, including old translations, before requesting a fresh frame. */
    private suspend fun captureRecognitionScreen(): Bitmap? =
        recognitionCaptureMutex.withLock {
            withContext(Dispatchers.Main) {
                var restoreVisibility: (() -> Unit)? = null
                try {
                    val bitmap = screenCaptureSession.captureCurrentScreen(
                        timeoutMs = 1500L,
                        requireFreshFrame = true,
                        prepareFreshFrame = {
                            restoreVisibility = windowManager.hideForCapture()
                            // Let the compositor replace the frame containing our overlays.
                            delay(150)
                        }
                    ) ?: return@withContext null
                    if (CaptureContentGuard.isProbablyProtected(bitmap)) {
                        bitmapController.releaseBitmap(bitmap)
                        throw ProtectedScreenCaptureException()
                    }
                    bitmap
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) {
                        restoreVisibility?.invoke()
                    }
                }
            }
        }

    private class ProtectedScreenCaptureException : Exception()

    private suspend fun showProtectedCaptureMessage(generation: Long) {
        runOnMainForDetectionGeneration(generation) {
            showProgressStatus(R.string.floating_capture_protected, autoHide = true)
            Toast.makeText(this, R.string.floating_capture_protected, Toast.LENGTH_LONG).show()
        }
    }

    private fun startSwipeTranslateMode() {
        stopObservation()
        if (showingOriginal) clearCurrentSession()
        if (!screenCaptureSession.isReady()) {
            AppLogger.log("FloatingOCR", "Swipe translate blocked: projection not ready")
            showProgressStatus(R.string.floating_capture_not_ready, autoHide = true)
            Toast.makeText(this, R.string.floating_capture_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val generation = advanceDetectionGeneration()
        showProgressStatus(R.string.floating_progress_capturing)
        detectJob = scope.launch(Dispatchers.Default) {
            val runningJob = currentCoroutineContext()[Job]
            var bitmap: Bitmap? = null
            try {
                bitmap = captureRecognitionScreen()
                if (bitmap == null) {
                    runOnMainForDetectionGeneration(generation) {
                        val reason = if (screenCaptureSession.isReady()) R.string.fx_no_frame else R.string.floating_capture_not_ready
                        showProgressStatus(reason, autoHide = true)
                        Toast.makeText(this@FloatingBallOverlayService, reason, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }
                val capturedBitmap = requireNotNull(bitmap)
                runOnMainForDetectionGeneration(generation) {
                    currentSession = TranslationResult(
                        imageName = "",
                        width = capturedBitmap.width,
                        height = capturedBitmap.height,
                        bubbles = emptyList()
                    )
                    syncOverlaySession()
                    replaceCurrentSessionBitmap(capturedBitmap)
                    rebuildAutoCloseReferenceFromCurrentSession()
                    bitmap = null
                    enterEditMode(showToast = false)
                    toggleCreateBubbleMode()
                    showProgressStatus(R.string.overlay_swipe_translate_ready, autoHide = true)
                    Toast.makeText(
                        this@FloatingBallOverlayService,
                        R.string.overlay_swipe_translate_ready,
                        Toast.LENGTH_SHORT
                    ).show()
                }
                AppLogger.log("FloatingOCR", "Swipe translate mode ready")
            } catch (_: ProtectedScreenCaptureException) {
                showProtectedCaptureMessage(generation)
            } catch (e: CancellationException) {
                AppLogger.log("FloatingOCR", "Swipe translate mode cancelled")
                throw e
            } catch (e: Exception) {
                AppLogger.log("FloatingOCR", "Swipe translate mode failed", e)
                runOnMainForDetectionGeneration(generation) {
                    showProgressStatus(R.string.floating_detect_failed, autoHide = true)
                    Toast.makeText(
                        this@FloatingBallOverlayService,
                        R.string.floating_detect_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                bitmapController.discardTransientCapture(bitmap)
                withContext(Dispatchers.Main + NonCancellable) {
                    if (detectJob === runningJob) {
                        detectJob = null
                    }
                    if (isDetectionGenerationCurrent(generation)) {
                        updateAutoCloseDetectionState()
                    }
                }
            }
        }
    }

    private fun toggleCreateBubbleMode() {
        if (!editConfirmCoordinator.isEditing) return
        editConfirmCoordinator.toggleCreateBubbleMode()
        val createBubbleEnabled = editConfirmCoordinator.createBubbleModeEnabled
        detectionOverlayView?.setCreateBubbleMode(createBubbleEnabled)
        if (!createBubbleEnabled) {
            setFloatingBallHidden(false)
        }
        updateAutoCloseDetectionState()
        updateEditButtons()
        if (createBubbleEnabled) {
            Toast.makeText(this, R.string.overlay_create_bubble_hint, Toast.LENGTH_SHORT).show()
        }
    }

    private fun cancelEditSession() {
        if (!editConfirmCoordinator.isEditing) return
        val restored = editConfirmCoordinator.cancelEdit()
        currentSession = restored ?: currentSession
        setFloatingBallHidden(false)
        detectionOverlayView?.setEditMode(false)
        detectionOverlayView?.setCreateBubbleMode(false)
        syncOverlaySession()
        refreshDetectionOverlayTouchability()
        updateAutoCloseDetectionState()
        updateEditModeToggleButton()
        updateEditButtons()
        Toast.makeText(this, R.string.overlay_edit_canceled, Toast.LENGTH_SHORT).show()
    }

    private fun finishEditSession(showToast: Boolean) {
        setFloatingBallHidden(false)
        detectionOverlayView?.setEditMode(false)
        detectionOverlayView?.setCreateBubbleMode(false)
        refreshDetectionOverlayTouchability()
        updateAutoCloseDetectionState()
        updateEditModeToggleButton()
        updateEditButtons()
        if (showToast) {
            Toast.makeText(this, R.string.overlay_edit_applied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmEditSession(confirmed: ImageUploadApproval? = null) {
        if (!editConfirmCoordinator.isEditing) return
        if (editConfirmCoordinator.confirmInFlight) return
        val session = currentSession ?: run {
            editConfirmCoordinator.reset()
            finishEditSession(showToast = false)
            return
        }
        val editLanguage = sessionLanguage ?: currentTranslationLanguage()
        val caps = OcrCapabilities(settingsStore)
        val vl = settingsStore.loadFloatingTranslateApiSettings().useVlDirectTranslate
        val baseRoute = caps.route(editLanguage, vl)
        val manual = !vl && caps.settings.manualBubblesUseApi && session.bubbles.any {
            it.source == BubbleSource.MANUAL && it.needsTranslationRetry()
        }
        val route = if (!baseRoute.available) baseRoute else if (manual) {
            if (caps.settings.hasApiCredentials()) OcrRoute.API else OcrRoute.MISSING_API
        } else baseRoute
        val approval = imageApproval(route, manual)
        if (!route.available || (route.uploads && approvedImages != approval && confirmed != approval)) {
            val builder = createAlertDialogBuilder(this).setTitle(editLanguage.displayName(this))
                .setMessage(route.label).setNegativeButton(android.R.string.cancel, null)
            if (route.available) builder.setPositiveButton(android.R.string.ok) { _, _ ->
                if (currentSession === session) confirmEditSession(approval)
            }
            showExtras(builder)
            return
        }
        val bitmapSnapshot = bitmapController.createEditSnapshot() ?: run {
            showProgressStatus(R.string.floating_capture_not_ready, autoHide = true)
            Toast.makeText(this, R.string.floating_capture_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val generation = advanceDetectionGeneration()
        showProgressStatus(R.string.overlay_empty_bubble_translating)
        if (!editConfirmCoordinator.startConfirm()) {
            bitmapController.releaseBitmap(bitmapSnapshot)
            return
        }
        detectJob = scope.launch(Dispatchers.Default + approval) {
            val runningJob = currentCoroutineContext()[Job]
            try {
                editConfirmCoordinator.confirm(
                    bitmapSnapshot = bitmapSnapshot,
                    session = session,
                    language = editLanguage,
                    effects = object : EditConfirmCoordinator.ConfirmEffects {
                        override suspend fun awaitModelErrorRetry(responseContent: String): Boolean {
                            return this@FloatingBallOverlayService.awaitModelErrorRetry(
                                generation,
                                responseContent
                            )
                        }

                        override fun onApiError(errorCode: LlmErrorCode, detail: String?) {
                            if (isDetectionGenerationCurrent(generation)) {
                                showApiErrorDialog(errorCode, detail)
                            }
                        }

                        override fun onRequiresVlModel() {
                            if (isDetectionGenerationCurrent(generation)) {
                                showProgressStatus(R.string.floating_vl_model_required, autoHide = true)
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    R.string.floating_vl_model_required,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }

                        override fun onTimedOut() {
                            if (isDetectionGenerationCurrent(generation)) {
                                showProgressStatus(R.string.floating_translate_timeout, autoHide = true)
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    R.string.floating_translate_timeout,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        override fun onCommitted(translation: TranslationResult) {
                            if (!isDetectionGenerationCurrent(generation) ||
                                !editConfirmCoordinator.isConfirmPending()
                            ) {
                                return
                            }
                            currentSession = translation
                            history.record(translation.bubbles)
                            editConfirmCoordinator.completeConfirm()
                            syncOverlaySession()
                            finishEditSession(showToast = false)
                            rebuildAutoCloseReferenceFromCurrentSession()
                            showProgressStatus(R.string.overlay_empty_bubble_translated, autoHide = true)
                            Toast.makeText(
                                this@FloatingBallOverlayService,
                                R.string.overlay_empty_bubble_translated,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            } finally {
                bitmapController.releaseBitmap(bitmapSnapshot)
                withContext(Dispatchers.Main + NonCancellable) {
                    if (detectJob === runningJob) {
                        detectJob = null
                    }
                    if (isDetectionGenerationCurrent(generation)) {
                        editConfirmCoordinator.acknowledgeConfirmEnded()
                        updateAutoCloseDetectionState()
                    }
                }
            }
        }
    }

    private fun appendManualBubble(rect: RectF) {
        val session = currentSession ?: return
        val nextId = (session.bubbles.maxOfOrNull { it.id } ?: -1) + 1
        val bubble = BubbleTranslation.pending(nextId, RectF(rect), "", BubbleSource.MANUAL)
        currentSession = session.copy(bubbles = session.bubbles + bubble)
        editConfirmCoordinator.setCreateBubbleMode(false)
        setFloatingBallHidden(false)
        syncOverlaySession()
        detectionOverlayView?.setCreateBubbleMode(false)
        updateAutoCloseDetectionState()
        updateEditButtons()
    }

    private fun syncOverlaySession() {
        val session = currentSession
        if (session == null) {
            detectionOverlayView?.clearDetections()
            detectionOverlayView?.setSourceBitmap(null)
            refreshDetectionOverlayTouchability()
            updateEditButtons()
            return
        }
        detectionOverlayView?.setTranslationSession(
            session.width,
            session.height,
            session.bubbles
        )
        detectionOverlayView?.setSourceBitmap(bitmapController.sessionBitmap)
        refreshDetectionOverlayTouchability()
        updateEditButtons()
    }

    private fun refreshDetectionOverlayTouchability() {
        val params = detectionLayoutParams ?: return
        val policy = resolveDetectionWindowPolicy()
        // Edit mode handles its own touches; the tap detector only serves the frozen opaque overlay.
        detectionOverlayView?.setScreenTapDetector(
            if (policy.touchable && !editConfirmCoordinator.isEditing) screenTapDetector else null
        )
        val newFlags = buildDetectionFlags(policy)
        if (params.flags == newFlags && params.alpha == policy.alpha) return
        params.flags = newFlags
        params.alpha = policy.alpha
        try {
            windowManager.updateViewLayout(detectionOverlayView, params)
        } catch (_: Exception) {
        }
        ensureControllerOnTop()
    }

    private fun replaceCurrentSessionBitmap(bitmap: Bitmap?) {
        if (bitmap != null) {
            bitmapController.adoptSessionFrame(bitmap)
        } else {
            bitmapController.clearSessionBitmap()
        }
        detectionOverlayView?.setSourceBitmap(bitmapController.sessionBitmap)
    }

    private fun clearCurrentSession(keepObserving: Boolean = false) {
        if (!keepObserving) stopObservation()
        restoring?.cancel()
        restoring = null
        detectionOverlayView?.showOriginal = false
        advanceDetectionGeneration()
        blankBubbleErrorDialog?.dismiss()
        blankBubbleErrorDialog = null
        currentSession = null
        sessionLanguage = null
        editConfirmCoordinator.reset()
        detectionOverlayView?.setEditMode(false)
        detectionOverlayView?.setCreateBubbleMode(false)
        detectionOverlayView?.clearDetections()
        setFloatingBallHidden(false)
        replaceCurrentSessionBitmap(null)
        clearAutoCloseReference()
        refreshDetectionOverlayTouchability()
        updateEditModeToggleButton()
        updateEditButtons()
    }

    private fun toggleMenuVisibility(menuPanel: View) {
        setMenuVisibility(menuPanel, !menuPanel.isVisible)
    }

    private fun setMenuVisibility(menuPanel: View, visible: Boolean) {
        menuPanel.isVisible = visible
        // Menu actions may be invoked while the ball is hidden by an edit gesture.
        // Restore it whenever the menu state changes so it remains the menu toggle target.
        setFloatingBallHidden(false)
        if (visible) updateEditButtons()
    }

    private fun showTranslationRegionDialog() {
        translationRegionDialog?.dismiss()
        // Stop any capture/retry before showing controls over the reader.
        clearCurrentSession()
        stopAutoCloseDetection()
        val metrics = currentDisplayMetrics() ?: return
        val themedContext = createAlertDialogBuilder(this).context
        val settings = settingsStore.loadFloatingTranslateApiSettings()
        val (left, right) = settingsStore.loadFloatingDetectionHorizontalInsets()
        val selector = FloatingRegionSelectionView(
            themedContext, metrics.widthPixels, metrics.heightPixels,
            RectF(left / 100f, settings.detectionTopInsetPercent / 100f,
                1f - right / 100f, 1f - settings.detectionBottomInsetPercent / 100f)
        )
        val root = android.widget.FrameLayout(themedContext)
        root.addView(selector, android.widget.FrameLayout.LayoutParams(-1, -1))
        val controls = android.view.LayoutInflater.from(themedContext)
            .inflate(R.layout.dialog_floating_translation_region, root, false)
        // Keep some screen available for starting a drag even with large fonts or in landscape.
        controls.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((metrics.heightPixels * 0.45f).toInt(), View.MeasureSpec.AT_MOST)
        )
        root.addView(controls, android.widget.FrameLayout.LayoutParams(-1, controls.measuredHeight, Gravity.BOTTOM))
        val dialog = android.app.Dialog(themedContext)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        val confirm = controls.findViewById<View>(R.id.region_confirm)
        selector.onSelectionChanged = { ready ->
            confirm.isEnabled = ready
            controls.visibility = if (ready) View.VISIBLE else View.INVISIBLE
        }
        confirm.setOnClickListener {
            val region = selector.selectedRegion()
            settingsStore.saveFloatingTranslateApiSettings(
                settingsStore.loadFloatingTranslateApiSettings().copy(
                    detectionTopInsetPercent = (region.top * 100).roundToInt(),
                    detectionBottomInsetPercent = ((1f - region.bottom) * 100).roundToInt()
                )
            )
            settingsStore.saveFloatingDetectionHorizontalInsets(
                (region.left * 100).roundToInt(), ((1f - region.right) * 100).roundToInt()
            )
            dialog.dismiss()
        }
        controls.findViewById<View>(R.id.region_cancel).setOnClickListener { dialog.dismiss() }
        controls.findViewById<View>(R.id.region_full_screen).setOnClickListener { selector.selectFullScreen() }
        dialog.window?.apply {
            setType(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            })
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        }
        dialog.setOnDismissListener {
            translationRegionDialog = null
            setFloatingBallHidden(false)
        }
        translationRegionDialog = dialog
        setFloatingBallHidden(true)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private fun performFloatingBallGestureAction(
        action: FloatingBallGestureAction,
        menuPanel: View
    ) {
        when (action) {
            FloatingBallGestureAction.START_TRANSLATE -> {
                setMenuVisibility(menuPanel, false)
                runTextDetection()
            }

            FloatingBallGestureAction.OPEN_MENU -> {
                toggleMenuVisibility(menuPanel)
            }

            FloatingBallGestureAction.CLEAR_SCREEN -> {
                setMenuVisibility(menuPanel, false)
                clearCurrentSession()
            }

            FloatingBallGestureAction.NONE -> Unit

            FloatingBallGestureAction.SWIPE_TRANSLATE -> {
                setMenuVisibility(menuPanel, false)
                startSwipeTranslateMode()
            }
        }
    }

    private fun prepareProjection(resultCode: Int, data: Intent) {
        AppLogger.log("FloatingOCR", "Preparing projection")
        releaseProjection()
        val metrics = currentDisplayMetrics() ?: return
        lastKnownDisplayMetrics = metrics
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return
        if (!screenCaptureSession.prepare(manager, resultCode, data, metrics, PixelFormat.RGBA_8888)) {
            AppLogger.log("FloatingOCR", "Projection preparation failed")
            stopSelf()
        }
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayMetrics(): DisplayMetrics? {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        return DisplayMetrics().also { display.getRealMetrics(it) }
    }

    private fun handleDisplayMetricsChange() {
        val metrics = currentDisplayMetrics() ?: return
        val last = lastKnownDisplayMetrics
        if (last != null &&
            last.widthPixels == metrics.widthPixels &&
            last.heightPixels == metrics.heightPixels &&
            last.densityDpi == metrics.densityDpi
        ) {
            return
        }
        translationRegionDialog?.dismiss()
        lastKnownDisplayMetrics = metrics
        if (!screenCaptureSession.isReady()) {
            return
        }
        AppLogger.log(
            "FloatingOCR",
            "Display metrics changed to ${metrics.widthPixels}x${metrics.heightPixels}; rebuilding capture"
        )
        // Captured frames, detection coordinates and the overlay session were all
        // produced for the previous display size: drop them and rebuild the capture
        // pipeline with the new metrics. The projection authorization stays valid,
        // so no new consent flow is required.
        scope.launch(Dispatchers.Main) {
            clearCurrentSession()
            if (!screenCaptureSession.reconfigure(metrics)) {
                AppLogger.log("FloatingOCR", "Projection reconfigure failed after display change")
            }
        }
    }

    private fun runTextDetection(expected: IntArray? = null) {
        if (expected == null) stopObservation()
        if (showingOriginal) clearCurrentSession()
        val regionBounds = selectedRegion()
        blankBubbleErrorDialog?.dismiss()
        blankBubbleErrorDialog = null
        if (editConfirmCoordinator.isEditing) {
            editConfirmCoordinator.reset()
            finishEditSession(showToast = false)
        }
        if (!screenCaptureSession.isReady()) {
            AppLogger.log("FloatingOCR", "Run detection blocked: projection not ready")
            showProgressStatus(R.string.floating_capture_not_ready, autoHide = true)
            Toast.makeText(this, R.string.floating_capture_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val generation = advanceDetectionGeneration()
        stopAutoCloseDetection()
        AppLogger.log("FloatingOCR", "Run detection started")
        showProgressStatus(R.string.floating_progress_capturing)
        val approval = approvedImages ?: return
        detectJob = scope.launch(Dispatchers.Default + approval) {
            val runningJob = currentCoroutineContext()[Job]
            val localModelLease = appContainer.localModelMemoryManager.acquire("FloatingOCR")
            try {
                while (true) {
                    var bitmap: Bitmap? = null
                    try {
                        bitmap = captureRecognitionScreen()
                        if (bitmap == null) {
                            AppLogger.log("FloatingOCR", "Capture screen returned null")
                            runOnMainForDetectionGeneration(generation) {
                                val reason = if (screenCaptureSession.isReady()) R.string.fx_no_frame else R.string.floating_capture_not_ready
                                showProgressStatus(reason, autoHide = true)
                                Toast.makeText(this@FloatingBallOverlayService, reason, Toast.LENGTH_LONG).show()
                            }
                            return@launch
                        }
                        val capturedBitmap = requireNotNull(bitmap)
                        if (!isDetectionGenerationCurrent(generation)) return@launch
                        runOnMainForDetectionGeneration(generation) {
                            showProgressStatus(R.string.floating_progress_detecting)
                        }
                        if (expected != null && (!expected.matchesScreen(regionBounds.sample(capturedBitmap)) ||
                                !withContext(Dispatchers.Main) { canObserve() && selectedRegion() == regionBounds })) {
                            runOnMainForDetectionGeneration(generation) { hideProgressStatusRunnable.run() }
                            return@launch
                        }
                        val floatingLanguage = currentTranslationLanguage()
                        val detector = pageRegionDetector ?: PageRegionDetector(
                            applicationContext,
                            settingsStore = settingsStore
                        ).also { pageRegionDetector = it }
                        val floatingSettings = settingsStore.loadFloatingTranslateApiSettings()
                        val (leftInset, rightInset) = settingsStore.loadFloatingDetectionHorizontalInsets()
                        val floatingApiSettings = settingsStore.loadResolvedFloatingTranslateApiSettings()
                        val visualApi = if (floatingSettings.useVlDirectTranslate) settingsStore.visualTranslationModel() else null
                        if (floatingSettings.useVlDirectTranslate && visualApi == null) {
                            settingsStore.saveFloatingTranslateApiSettings(floatingSettings.copy(useVlDirectTranslate = false))
                            runOnMainForDetectionGeneration(generation) {
                                Toast.makeText(this@FloatingBallOverlayService, R.string.ai_vl_disabled, Toast.LENGTH_LONG).show()
                            }
                            return@launch
                        }
                        val useVlDirectTranslate = visualApi != null
                        val route = OcrCapabilities(settingsStore).route(floatingLanguage, useVlDirectTranslate)
                        val actual = ImageUploadApproval.captureFloating(settingsStore.loadResolvedOcrApiSettings(), visualApi)
                        if (!route.available || actual != approval || (route.uploads && approvedRoute != route)) {
                            runOnMainForDetectionGeneration(generation) {
                                stopObservation()
                                if (route.available) {
                                    hideProgressStatusRunnable.run()
                                    selectLanguage(floatingLanguage)
                                } else {
                                    showProgressStatus(route.label, autoHide = true)
                                }
                            }
                            return@launch
                        }
                        val onlyBubbles = settingsStore.loadFloatingOnlyRecognizeBubbles()
                        val vlLayout = if (useVlDirectTranslate) detectVlWithinInsets(capturedBitmap,
                            floatingSettings.detectionTopInsetPercent, floatingSettings.detectionBottomInsetPercent,
                            leftInset, rightInset, detector)?.let { layout ->
                                if (onlyBubbles) layout.copy(targets = layout.targets.filter {
                                    it.source == BubbleSource.BUBBLE_DETECTOR
                                }) else layout
                            } else null
                        val detectedRegions = if (useVlDirectTranslate) vlLayout?.targets?.map {
                            com.manga.translate.detection.PageRegion(it.id, it.rect, it.source, it.maskContour)
                        } else detectWithinInsets(
                            capturedBitmap,
                            floatingSettings.detectionTopInsetPercent,
                            floatingSettings.detectionBottomInsetPercent,
                            leftInset, rightInset
                        ) { input -> detector.detect(input, logTag = "FloatingOCR")?.regions }
                        if (!isDetectionGenerationCurrent(generation)) return@launch
                        val regions = detectedRegions?.filter { !onlyBubbles || it.source == BubbleSource.BUBBLE_DETECTOR }
                        if (regions == null) {
                            AppLogger.log("FloatingOCR", "Page region detection returned null")
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(R.string.floating_detect_failed, autoHide = true)
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    R.string.floating_detect_failed,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            return@launch
                        }
                        val balloonCount = regions.count { it.source == BubbleSource.BUBBLE_DETECTOR }
                        val freeTextCount = regions.count { it.source == BubbleSource.TEXT_DETECTOR }
                        AppLogger.log(
                            "FloatingOCR",
                            "Detected regions=${regions.size} balloons=$balloonCount freeText=$freeTextCount"
                        )
                        val floatingTimeoutMs = floatingSettings.timeoutSeconds * 1000
                        val regionBubbles = regions.map { region ->
                            BubbleTranslation.pending(
                                id = region.id,
                                rect = region.rect,
                                originalText = "",
                                source = region.source,
                                maskContour = region.maskContour
                            )
                        }
                        val vlOutcome = if (visualApi != null) {
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(
                                    getString(R.string.floating_progress_vl_translating, regionBubbles.size)
                                )
                            }
                            com.manga.translate.platform.PipelineBitmapDecoder.openCropSource(capturedBitmap).use { source ->
                                appContainer.vlPageTranslationCoordinator.translate(source, requireNotNull(vlLayout),
                                    visualApi, floatingLanguage, settingsStore.timeoutMs(visualApi),
                                    settingsStore.retries(visualApi), useCache = true)
                            }
                        } else {
                            null
                        }
                        if (!isDetectionGenerationCurrent(generation)) return@launch
                        if (vlOutcome?.requiresVlModel == true) {
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(R.string.floating_vl_model_required, autoHide = true)
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    R.string.floating_vl_model_required,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            return@launch
                        }
                        val translatedBubbles = if (useVlDirectTranslate) {
                            if (vlOutcome?.timedOut == true) {
                                null
                            } else {
                                vlOutcome?.bubbles ?: emptyList()
                            }
                        } else {
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(
                                    getString(R.string.floating_progress_recognizing, regionBubbles.size)
                                )
                            }
                            val bubbles = recognizeFloatingTextBubbles(
                                bitmap = capturedBitmap,
                                regions = regions,
                                language = floatingLanguage,
                                concurrency = floatingSettings.ocrConcurrencyLimit
                            )
                            if (!isDetectionGenerationCurrent(generation)) return@launch
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(R.string.floating_progress_translating)
                            }
                            floatingBubbleTranslationCoordinator.translateTextBubbles(
                                bubbles = bubbles,
                                timeoutMs = floatingTimeoutMs,
                                retryCount = FLOATING_TRANSLATE_RETRY_COUNT,
                                promptAsset = FLOAT_PROMPT_ASSET,
                                apiSettings = floatingApiSettings,
                                language = floatingLanguage
                            )
                        }
                        if (!isDetectionGenerationCurrent(generation)) return@launch
                        if (translatedBubbles == null) {
                            AppLogger.log("FloatingOCR", "Translate timeout")
                            runOnMainForDetectionGeneration(generation) {
                                showProgressStatus(R.string.floating_translate_timeout, autoHide = true)
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    R.string.floating_translate_timeout,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            return@launch
                        }
                        if (!isDetectionGenerationCurrent(generation)) return@launch
                        val resolvedTranslation = executeWithModelResponseRetries("FloatingOCR") {
                            val firstPass = TranslationResult(
                                imageName = "",
                                width = capturedBitmap.width,
                                height = capturedBitmap.height,
                                bubbles = translatedBubbles
                            )
                            if (firstPass.bubbles.any { it.needsTranslationRetry() }) {
                                emptyBubbleCoordinator.process(
                                    bitmap = capturedBitmap,
                                    baseTranslation = firstPass,
                                    timeoutMs = floatingTimeoutMs,
                                    retryCount = FLOATING_TRANSLATE_RETRY_COUNT,
                                    floatPromptAsset = FLOAT_PROMPT_ASSET,
                                    floatVlPromptAsset = FLOAT_VL_PROMPT_ASSET,
                                    maxVlConcurrency = MAX_FLOATING_TASK_CONCURRENCY,
                                    language = floatingLanguage
                                ).let { outcome ->
                                    if (outcome.requiresVlModel || outcome.timedOut) {
                                        return@let firstPass
                                    }
                                    outcome.translation
                                }
                            } else {
                                firstPass
                            }
                        }
                        if (expected != null && !withContext(Dispatchers.Main) {
                                canObserve() && selectedRegion() == regionBounds &&
                                    cleanSample(regionBounds)?.matchesScreen(expected) == true && canObserve()
                            }) {
                            runOnMainForDetectionGeneration(generation) { hideProgressStatusRunnable.run() }
                            return@launch
                        }
                        runOnMainForDetectionGeneration(generation) {
                            val proofreadingModeEnabled = settingsStore
                                .loadFloatingTranslateApiSettings()
                                .proofreadingModeEnabled
                            currentSession = TranslationResult(
                                imageName = "",
                                width = resolvedTranslation.width,
                                height = resolvedTranslation.height,
                                bubbles = resolvedTranslation.bubbles
                            )
                            syncOverlaySession()
                            sessionLanguage = floatingLanguage
                            history.record(resolvedTranslation.bubbles)
                            replaceCurrentSessionBitmap(capturedBitmap)
                            rebuildAutoCloseReferenceFromCurrentSession()
                            bitmap = null
                            if (proofreadingModeEnabled) {
                                enterEditMode(showToast = true)
                                controllerMenuPanel?.let { setMenuVisibility(it, true) }
                                updateEditButtons()
                                showProgressStatus(
                                    getString(R.string.floating_progress_done, resolvedTranslation.bubbles.size),
                                    autoHide = false
                                )
                            } else {
                                showProgressStatus(
                                    getString(R.string.floating_progress_done, resolvedTranslation.bubbles.size),
                                    autoHide = true
                                )
                                Toast.makeText(
                                    this@FloatingBallOverlayService,
                                    getString(R.string.floating_detected_count, resolvedTranslation.bubbles.size),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            if (!useVlDirectTranslate) offerLanguageHint(floatingLanguage, resolvedTranslation.bubbles)
                        }
                        AppLogger.log(
                            "FloatingOCR",
                            "Run detection finished bubbles=${resolvedTranslation.bubbles.size}"
                        )
                        break
                    } catch (_: ProtectedScreenCaptureException) {
                        showProtectedCaptureMessage(generation)
                        return@launch
                    } catch (e: LlmResponseException) {
                        AppLogger.log("FloatingOCR", "Floating detection model response invalid", e)
                        if (expected != null) {
                            runOnMainForDetectionGeneration(generation) {
                                stopObservation()
                                showProgressStatus(R.string.floating_detect_failed, autoHide = true)
                            }
                            break
                        }
                        if (!awaitModelErrorRetry(generation, e.responseContent)) {
                            break
                        }
                    } catch (e: LlmRequestException) {
                        AppLogger.log("FloatingOCR", "Floating detection request failed", e)
                        runOnMainForDetectionGeneration(generation) {
                            if (expected != null) stopObservation()
                            showApiErrorDialog(e.errorCode, e.responseBody)
                        }
                        break
                    } catch (e: CancellationException) {
                        AppLogger.log("FloatingOCR", "Floating detection cancelled")
                        throw e
                    } catch (e: Exception) {
                        AppLogger.log("FloatingOCR", "Floating detection failed", e)
                        runOnMainForDetectionGeneration(generation) {
                            showProgressStatus(R.string.floating_detect_failed, autoHide = true)
                            Toast.makeText(
                                this@FloatingBallOverlayService,
                                R.string.floating_detect_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        break
                    } finally {
                        bitmapController.discardTransientCapture(bitmap)
                    }
                }
            } finally {
                localModelLease.close()
                withContext(Dispatchers.Main + NonCancellable) {
                    if (detectJob === runningJob) {
                        detectJob = null
                    }
                    if (isDetectionGenerationCurrent(generation)) {
                        updateAutoCloseDetectionState()
                    }
                }
            }
        }
    }

    private suspend fun recognizeFloatingTextBubbles(
        bitmap: Bitmap,
        regions: List<PageRegion>,
        language: TranslationLanguage,
        concurrency: Int
    ): List<BubbleTranslation> = coroutineScope {
        val semaphore = Semaphore(concurrency.coerceIn(1, MAX_FLOATING_TASK_CONCURRENCY))
        regions.map { region ->
            async(Dispatchers.Default) {
                semaphore.withPermit {
                    val bubble = BubbleTranslation.pending(
                        id = region.id,
                        rect = region.rect,
                        originalText = "",
                        source = region.source,
                        maskContour = region.maskContour
                    )
                    val crop = bitmapController.cropRegion(bitmap, region.rect)
                    if (crop == null) {
                        throw IllegalStateException("Unable to crop OCR region")
                    }
                    val text = try {
                        recognizeFloatingBubbleText(
                            crop = crop,
                            language = language,
                            bubbleSource = region.source,
                            detectedLineRects = mapPageLineRectsToCrop(
                                region.textLineRects,
                                region.rect,
                                crop.width,
                                crop.height
                            )
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.log(
                            "FloatingOCR",
                            "Floating OCR recognize failed language=${language.name}",
                            e
                        )
                        throw e
                    } finally {
                        bitmapController.releaseBitmap(crop)
                    }
                    if (text.isBlank() && region.source == BubbleSource.TEXT_DETECTOR) {
                        null
                    } else {
                        bubble.withRecognizedOriginalText(text)
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun showModelErrorDialog(
        responseContent: String,
        onContinue: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null
    ) {
        blankBubbleErrorDialog?.dismiss()
        var resolved = false
        val dialog = com.manga.translate.platform.showModelErrorDialog(
            context = this,
            responseContent = responseContent,
            onRetry = {
                resolved = true
                onContinue?.invoke()
            },
            onSkip = {
                resolved = true
                onCancel?.invoke()
            },
            windowType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        )
        dialog.setOnDismissListener {
            if (blankBubbleErrorDialog === dialog) {
                blankBubbleErrorDialog = null
            }
            if (!resolved) {
                onCancel?.invoke()
            }
        }
        blankBubbleErrorDialog = dialog
    }

    private suspend fun awaitModelErrorRetry(generation: Long, responseContent: String): Boolean {
        return withContext(Dispatchers.Main) {
            if (!isDetectionGenerationCurrent(generation)) {
                return@withContext false
            }
            val decision = CompletableDeferred<Boolean>()
            showModelErrorDialog(
                responseContent = responseContent,
                onContinue = { decision.complete(true) },
                onCancel = { decision.complete(false) }
            )
            decision.await()
        }
    }

    private fun showApiErrorDialog(errorCode: LlmErrorCode, detail: String?) {
        showApiErrorDialog(errorCode.value, detail)
    }

    private fun showApiErrorDialog(
        errorCode: String,
        detail: String?
    ) {
        blankBubbleErrorDialog?.dismiss()
        val message = getString(
            R.string.api_request_failed_message,
            ErrorDialogFormatter.formatApiErrorMessage(this, errorCode, detail)
        )
        val dialog = createAlertDialogBuilder(this)
            .setTitle(R.string.api_request_failed_title)
            .setScrollableMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .createWithScrollableMessage()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setType(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        )
        dialog.setOnDismissListener {
            if (blankBubbleErrorDialog === dialog) {
                blankBubbleErrorDialog = null
            }
        }
        blankBubbleErrorDialog = dialog
        dialog.show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBallGesture(
        target: FloatingBallView,
        menuPanel: View,
        params: WindowManager.LayoutParams
    ) {
        val touchSlop = (3f * resources.displayMetrics.density)
        val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downRawX = 0f
        var downRawY = 0f
        var downX = 0
        var downY = 0
        var dragging = false
        var isPointerDown = false
        var longPressTriggered = false
        var tapCount = 0
        val commitTapRunnable = Runnable {
            if (isPointerDown) {
                return@Runnable
            }
            val gestureSettings = settingsStore.loadFloatingTranslateApiSettings()
            when (tapCount.coerceAtMost(3)) {
                1 -> target.performClick()
                2 -> performFloatingBallGestureAction(gestureSettings.doubleTapAction, menuPanel)
                3 -> performFloatingBallGestureAction(gestureSettings.tripleTapAction, menuPanel)
            }
            tapCount = 0
        }
        val longPressRunnable = Runnable {
            if (!isPointerDown || dragging || tapCount != 0) {
                return@Runnable
            }
            longPressTriggered = true
            performFloatingBallGestureAction(
                settingsStore.loadFloatingTranslateApiSettings().longPressAction,
                menuPanel
            )
        }
        target.onPerformClick = {
            performFloatingBallGestureAction(
                settingsStore.loadFloatingTranslateApiSettings().singleTapAction,
                menuPanel
            )
        }
        target.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downX = params.x
                    downY = params.y
                    dragging = false
                    isPointerDown = true
                    longPressTriggered = false
                    updateFloatingBallPressedState(target, pressed = true)
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (tapCount == 0) {
                        mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val shouldStartDragging = abs(dx) > touchSlop || abs(dy) > touchSlop
                    if (menuPanel.isVisible && shouldStartDragging) {
                        setMenuVisibility(menuPanel, false)
                    }
                    if (!dragging && shouldStartDragging) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        mainHandler.removeCallbacks(commitTapRunnable)
                        tapCount = 0
                        dragging = true
                        updateFloatingBallPressedState(target, pressed = false)
                    }
                    if (!dragging) {
                        return@setOnTouchListener true
                    }
                    params.x = (downX + dx).toInt().coerceAtLeast(0)
                    params.y = (downY + dy).toInt().coerceAtLeast(0)
                    windowManager.updateViewLayout(controllerRoot, params)
                    controllerRoot?.post { updateControllerPanel() }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    isPointerDown = false
                    updateFloatingBallPressedState(target, pressed = false)
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        return@setOnTouchListener true
                    }
                    if (longPressTriggered) {
                        longPressTriggered = false
                        return@setOnTouchListener true
                    }
                    tapCount = (tapCount + 1).coerceAtMost(3)
                    mainHandler.removeCallbacks(commitTapRunnable)
                    if (tapCount >= 3) {
                        performFloatingBallGestureAction(
                            settingsStore.loadFloatingTranslateApiSettings().tripleTapAction,
                            menuPanel
                        )
                        tapCount = 0
                    } else {
                        mainHandler.postDelayed(commitTapRunnable, doubleTapTimeout)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    isPointerDown = false
                    tapCount = 0
                    longPressTriggered = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.removeCallbacks(commitTapRunnable)
                    dragging = false
                    updateFloatingBallPressedState(target, pressed = false)
                    false
                }

                else -> true
            }
        }
    }

    private fun removeOverlay() {
        stopAutoCloseDetection()
        controllerPanelWindow?.detach()
        controllerPanelWindow = null
        val root = controllerRoot
        if (root != null) {
            try {
                windowManager.removeView(root)
            } catch (_: Exception) {
            }
        }
        val detection = detectionOverlayView
        if (detection != null) {
            try {
                windowManager.removeView(detection)
            } catch (_: Exception) {
            }
        }
        controllerRoot = null
        controllerLayoutParams = null
        controllerMenuPanel = null
        controllerBallView = null
        detectionOverlayView = null
        detectionLayoutParams = null
        editModeToggleButton = null
        swipeTranslateButton = null
        addBubbleButton = null
        confirmEditButton = null
        cancelEditButton = null
        progressStatusView = null
    }

    private fun releaseProjection() {
        advanceDetectionGeneration()
        screenCaptureSession.release()
    }

    private fun shouldRunAutoCloseDetection(): Boolean {
        val settings = settingsStore.loadFloatingTranslateApiSettings()
        return !destroyed && observer == null && !showingOriginal && settings.autoCloseOnScreenChangeEnabled &&
            currentSession != null &&
            !editConfirmCoordinator.isEditing &&
            !editConfirmCoordinator.createBubbleModeEnabled &&
            detectJob?.isActive != true &&
            screenCaptureSession.isReady() &&
            bitmapController.autoCloseReferenceFrame != null
    }

    private fun updateAutoCloseDetectionState() {
        if (shouldRunAutoCloseDetection()) {
            startAutoCloseDetection()
        } else {
            stopAutoCloseDetection()
        }
    }

    private fun startAutoCloseDetection() {
        if (!shouldRunAutoCloseDetection()) return
        mainHandler.removeCallbacks(autoCloseCheckRunnable)
        scheduleNextAutoCloseCheck()
    }

    private fun stopAutoCloseDetection() {
        mainHandler.removeCallbacks(autoCloseCheckRunnable)
        autoCloseCheckJob?.cancel()
        autoCloseCheckJob = null
    }

    private fun scheduleNextAutoCloseCheck() {
        if (!shouldRunAutoCloseDetection()) return
        mainHandler.removeCallbacks(autoCloseCheckRunnable)
        mainHandler.postDelayed(autoCloseCheckRunnable, AUTO_CLOSE_SCREEN_CHECK_INTERVAL_MS)
    }

    private fun rebuildAutoCloseReferenceFromCurrentSession() {
        bitmapController.rebuildAutoCloseReference(bitmapController.sessionBitmap)
        updateAutoCloseDetectionState()
    }

    private fun clearAutoCloseReference() {
        bitmapController.clearAutoCloseReference()
        stopAutoCloseDetection()
    }

    private suspend fun detectScreenChangeAgainstReference(): Boolean {
        val reference = bitmapController.autoCloseReferenceFrame ?: return false
        val currentScreen = screenCaptureSession.captureCurrentScreen(
            timeoutMs = AUTO_CLOSE_CAPTURE_TIMEOUT_MS,
            requireFreshFrame = true
        ) ?: return false
        try {
            val current = bitmapController.createScreenChangeReferenceFrame(currentScreen) ?: return false
            try {
                return bitmapController.hasMeaningfulScreenChange(reference, current)
            } finally {
                bitmapController.releaseBitmap(current.bitmap)
            }
        } finally {
            bitmapController.releaseBitmap(currentScreen)
        }
    }

    private object ServiceInfoForegroundTypes {
        const val MEDIA_PROJECTION = 0x00000020
    }

    companion object {
        const val ACTION_START = "com.manga.translate.action.FLOATING_START"
        const val ACTION_STOP = "com.manga.translate.action.FLOATING_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_LANGUAGE = "extra_language"
        const val EXTRA_OCR_ROUTE = "extra_ocr_route"
        private const val FLOATING_PROGRESS_HIDE_DELAY_MS = 2_000L
        private const val CHANNEL_ID = "floating_detect_channel"
        private const val NOTIFICATION_ID = 2002
        private const val FLOAT_PROMPT_ASSET = "prompts/float_llm_prompts.json"
        private const val FLOAT_VL_PROMPT_ASSET = "prompts/vl_page_prompts.json"
        private const val FLOATING_TRANSLATE_RETRY_COUNT = 1
        private const val MAX_FLOATING_TASK_CONCURRENCY = 50
        private const val AUTO_CLOSE_SCREEN_CHECK_INTERVAL_MS = 900L
        private const val AUTO_CLOSE_CAPTURE_TIMEOUT_MS = 1200L
    }
}

private fun Intent.getParcelableIntentExtraCompat(key: String): Intent? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(key, Intent::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(key)
    }
}
