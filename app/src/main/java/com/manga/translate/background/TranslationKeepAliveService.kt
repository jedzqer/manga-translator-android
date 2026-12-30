package com.manga.translate.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.manga.translate.R
import com.manga.translate.app.MainActivity
import com.manga.translate.detection.LocalModelMemoryManager
import com.manga.translate.di.appContainer
import com.manga.translate.library.TypesetOptions
import com.manga.translate.library.LibraryUiBridge
import com.manga.translate.platform.AppLogger
import com.manga.translate.platform.GlobalTaskProgressStore
import com.manga.translate.platform.TaskProgressWriter
import com.manga.translate.platform.TranslationCancellationRegistry
import com.manga.translate.storage.TranslationTaskDescriptor
import com.manga.translate.storage.TranslationTaskPersistence
import com.manga.translate.storage.toFolderTasks
import com.manga.translate.translation.TranslationPause
import com.manga.translate.translation.ImageUploadApproval
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class TranslationKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        AppLogger.logFatal("TranslationKeepAlive", "Uncaught coroutine exception", throwable)
        applicationContext.appContainer.crashStateStore.markCrashed()
        taskPersistence.clear()
    }
    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + serviceExceptionHandler)
    private val taskPersistence by lazy(LazyThreadSafetyMode.NONE) {
        TranslationTaskPersistence(applicationContext)
    }
    private var pauseGate: TranslationPause? = null
    private var translationJob: Job? = null
    private val taskRegistry = KeepAliveTaskRegistry()
    private var localModelLease: LocalModelMemoryManager.LocalModelLease? = null
    private var currentTaskLabel: String = ""
    private var taskProgress: TaskProgressWriter? = null
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        serviceScope.launch {
            GlobalTaskProgressStore.state.collect { state ->
                if (state.taskId != taskProgress?.taskId || !state.visible || state.terminal) return@collect
                notifyProgress(this@TranslationKeepAliveService, state.title,
                    getString(R.string.translation_keepalive_message), state.detail, state.progress, state.total)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent != null && intent.action in setOf(ACTION_CANCEL_TRANSLATION, ACTION_PAUSE, ACTION_RESUME)) {
            val run = translationQueue.state.value.active
            val requestedId = intent.getStringExtra(EXTRA_TASK_ID)
            if (intent.action == ACTION_CANCEL_TRANSLATION && requestedId != null && taskProgress?.taskId == requestedId) {
                handleCancelTranslation()
            } else if (run != null && run.taskId == requestedId) {
                when (intent.action) {
                    ACTION_PAUSE -> if (run.phase == QueuePhase.RUNNING && pauseGate != null) {
                        translationQueue.phase(run.taskId, QueuePhase.PAUSING)
                        taskProgress?.status(getString(R.string.queue_pausing))
                        pauseGate?.pause()
                    }
                    ACTION_RESUME -> if (run.phase == QueuePhase.PAUSED || run.phase == QueuePhase.PAUSING) {
                        if (run.phase == QueuePhase.PAUSED) acquireResources()
                        translationQueue.phase(run.taskId, QueuePhase.RUNNING)
                        taskProgress?.status(getString(R.string.queue_running))
                        pauseGate?.resume()
                    }
                }
            } else if (!taskRegistry.hasActiveTasks) stopSelf(startId)
            return START_NOT_STICKY
        }
        ensureForegroundNotificationChannel()
        val title = intent?.getStringExtra(EXTRA_TITLE)
            ?: getString(R.string.translation_keepalive_title)
        val message = intent?.getStringExtra(EXTRA_MESSAGE)
            ?: getString(R.string.translation_keepalive_message)
        val content = intent?.getStringExtra(EXTRA_CONTENT)
            ?: getString(R.string.translation_preparing)
        when (intent?.action) {
            ACTION_START_TRANSLATION_TASK, ACTION_CONTINUE_QUEUE -> {
                if (intent.action == ACTION_CONTINUE_QUEUE) {
                    translationQueue.hold(false)
                } else {
                    takePendingTranslationTask(intent)?.let {
                        if (taskRegistry.translationActive || translationQueue.state.value.hold) {
                            LibraryUiBridge.showToast(R.string.queue_queued)
                        }
                        translationQueue.append(QueueItem(requireNotNull(intent.getStringExtra(EXTRA_TASK_ID)), it))
                    }
                }
                if (!taskRegistry.translationActive) {
                    startForeground(NOTIFICATION_ID, buildNotification(this, title, message, content, null, null))
                    drainQueue()
                }
                return START_NOT_STICKY
            }
            ACTION_START_EXPORT_TASK -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                taskRegistry.startExport(
                    ExportKeepAliveTask(
                        id = taskId,
                        title = title,
                        message = message,
                        content = content
                    )
                )
                if (!taskRegistry.translationActive) {
                    showExportProgress(taskRegistry.foregroundExportTask!!)
                }
                return START_NOT_STICKY
            }
            ACTION_UPDATE_EXPORT_TASK -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                val updatedTask = taskRegistry.updateExport(
                    taskId = taskId,
                    content = content,
                    progress = intent.getIntExtra(EXTRA_PROGRESS, -1).takeIf { it >= 0 },
                    total = intent.getIntExtra(EXTRA_TOTAL, -1).takeIf { it >= 0 }
                )
                if (updatedTask != null && !taskRegistry.translationActive) {
                    showExportProgress(updatedTask)
                }
                return START_NOT_STICKY
            }
            ACTION_FINISH_EXPORT_TASK -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                taskRegistry.updateExport(taskId = taskId, content = content)
                val finishedTask = taskRegistry.finishExport(taskId) ?: return START_NOT_STICKY
                if (!taskRegistry.translationActive) {
                    finishExportTask(finishedTask, intent.getBooleanExtra(EXTRA_FAILED, false))
                }
                return START_NOT_STICKY
            }
            else -> {
                // Keep an in-flight translation running; unknown starts must not kill it.
                if (taskRegistry.translationActive) {
                    return START_NOT_STICKY
                }
                if (intent == null) {
                    // System may still restart a previous sticky instance — never auto-resume.
                    AppLogger.log("Library", "Service restart with null intent — discarding pending translation")
                    finishIdleTask(
                        clearPersistedTask = true
                    )
                    return START_NOT_STICKY
                }
                finishIdleTask(
                    clearPersistedTask = false
                )
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Never silently drain orphaned items on an unrelated start after an unexpected teardown.
        if (translationQueue.state.value.waiting.isNotEmpty()) translationQueue.hold(true)
        taskProgress?.let { translationQueue.finish(it.taskId, QueueResult.CANCELED) }
        val activeJob = translationJob
        translationJob = null
        taskRegistry.finishTranslation()
        if (activeJob?.isActive == true) {
            // Service teardown is not a user cancel; still free UI and drop this process's job.
            activeJob.cancel()
        }
        // A canceled Job may still be cleaning up and has not published its terminal snapshot yet.
        taskProgress?.cancel(getString(R.string.translation_keepalive_title), getString(R.string.translation_canceled))
        taskProgress?.let {
            GlobalTaskProgressStore.release(it.taskId)
            LibraryUiBridge.clearModelErrors(it.taskId)
        }
        taskPersistence.clear()
        releaseLocalModelLease()
        serviceScope.cancel()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun handleCancelTranslation() {
        if (TranslationCancellationRegistry.requestCancel()) {
            cancelActionEnabled = false
            taskProgress?.status(getString(R.string.translation_canceling))
        } else {
            // A cancel request arrived with nothing to cancel (e.g. a stale
            // intent); stop the service only when no other task keeps it alive.
            if (!taskRegistry.hasActiveTasks) {
                stopSelf()
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "MangaTranslator:TranslationKeepAlive"
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MILLIS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
            }
        }
        wakeLock = null
    }

    private fun finishIdleTask(
        clearPersistedTask: Boolean
    ) {
        // Never tear down while a translation job is still running.
        if (taskRegistry.translationActive) return
        if (clearPersistedTask) {
            taskPersistence.clear()
        }
        taskProgress?.let { GlobalTaskProgressStore.release(it.taskId) }
        releaseLocalModelLease()
        releaseWakeLock()
        val exportTask = taskRegistry.foregroundExportTask
        if (exportTask != null) {
            showExportProgress(exportTask)
        } else {
            cancelActionEnabled = false
            if (!GlobalTaskProgressStore.state.value.terminal) GlobalTaskProgressStore.reset()
            // A continue intent may already be queued while the held item is becoming visible.
            stopSelf(latestStartId)
        }
    }

    private fun drainQueue() {
        if (taskRegistry.translationActive) return
        val run = translationQueue.claim()
        if (run == null) {
            finishIdleTask(clearPersistedTask = true)
            return
        }
        currentTaskLabel = describeTaskLabel(this, run.item.descriptor)
        taskRegistry.startTranslation()
        startTranslationTask(run.item.descriptor, run.taskId)
    }

    private fun acquireResources() {
        acquireWakeLock()
        localModelLease = applicationContext.appContainer.localModelMemoryManager.acquire("TranslationKeepAlive")
    }

    private fun startTranslationTask(descriptor: TranslationTaskDescriptor, taskId: String) {
        if (translationJob?.isActive == true) return
        // Install identity before begin emits, so the first notification carries the new cancel token.
        taskProgress = TaskProgressWriter(taskId)
        cancelActionEnabled = true
        val progress = GlobalTaskProgressStore.begin(taskId,
            getString(R.string.translation_keepalive_title), getString(R.string.translation_preparing))
        taskProgress = progress
        taskPersistence.save(descriptor)
        acquireResources()
        translationJob = if (descriptor.mode == TranslationTaskPersistence.MODE_TYPESET) {
            descriptor.collectionFolderPath?.let { startTypesetting(File(it), progress, descriptor.typesetOptions) }
        } else {
            launchTranslation(descriptor, progress, taskId)
        }
        val startedJob = translationJob
        if (startedJob == null) {
            progress.fail(getString(R.string.translation_keepalive_title), GlobalTaskProgressStore.state.value.detail)
            finishRun(progress)
            return
        }
        translationQueue.trackWriter(startedJob)
        startedJob.invokeOnCompletion { failure ->
            serviceScope.launch {
                if (translationJob !== startedJob) return@launch
                if (failure is CancellationException) {
                    progress.cancel(getString(R.string.translation_keepalive_title), getString(R.string.translation_canceled))
                } else if (failure != null) {
                    progress.fail(getString(R.string.translation_keepalive_title), getString(R.string.translation_failed))
                }
                finishRun(progress)
            }
        }
    }

    private fun finishRun(progress: TaskProgressWriter) {
        translationJob = null
        pauseGate = null
        cancelActionEnabled = false
        LibraryUiBridge.clearModelErrors(progress.taskId)
        maybeNotifyTranslationFinished()
        taskPersistence.clear()
        releaseLocalModelLease()
        releaseWakeLock()
        val state = GlobalTaskProgressStore.state.value
        val result = when {
            state.canceled -> QueueResult.CANCELED
            state.error || !state.terminal -> QueueResult.FAILED
            else -> QueueResult.DONE
        }
        serviceScope.launch {
            // Keep ownership through acknowledgement. Yield also bounds synchronous validation failures.
            if (LibraryUiBridge.pendingErrors.value.any { it.taskId == progress.taskId }) {
                translationQueue.phase(progress.taskId, QueuePhase.AWAITING_ACK)
                LibraryUiBridge.pendingErrors.first { errors -> errors.none { it.taskId == progress.taskId } }
            }
            yield()
            taskRegistry.finishTranslation()
            GlobalTaskProgressStore.release(progress.taskId)
            taskProgress = null
            translationQueue.finish(progress.taskId, result, state.detail)
            drainQueue()
        }
    }

    private fun startTypesetting(folder: File, progress: TaskProgressWriter, options: TypesetOptions): Job {
        val title = getString(when {
            options.page != null -> R.string.typeset_page
            options.rebuild != null -> R.string.typeset_again
            else -> R.string.folder_typeset
        })
        val job = serviceScope.launch {
            try {
                val result = appContainer.folderTypesetter.prepare(folder, options) { page, total ->
                    progress.show(title, getString(R.string.typeset_progress, page, total), page, total)
                }
                val prefs = appContainer.libraryPreferencesGateway
                // A pending rebuild must respect a later explicit disable.
                if (result.prepared > 0 && (options.rebuild == null || prefs.isTypesettingEnabled(folder))) {
                    prefs.publishTypesetting(folder)
                }
                val errors = listOfNotNull(
                    result.missing?.let { getString(R.string.typeset_missing_image, it) },
                    result.failures.takeIf { it.isNotEmpty() }?.let {
                        getString(R.string.typeset_failed_pages, it.joinToString(limit = 20))
                    }
                )
                when {
                    errors.isNotEmpty() -> progress.fail(title, errors.joinToString("\n"))
                    result.prepared == 0 -> progress.complete(title, getString(R.string.typeset_empty))
                    else -> progress.complete(title, getString(R.string.typeset_done))
                }
            } catch (e: CancellationException) {
                // Completed regions may already be on disk. Refresh views without enabling a new folder.
                val prefs = appContainer.libraryPreferencesGateway
                if (prefs.isTypesettingEnabled(folder)) prefs.publishTypesetting(folder)
                throw e
            } catch (e: Exception) {
                AppLogger.log("Typesetting", "Folder preparation failed", e)
                progress.fail(title, getString(R.string.typeset_failed))
            } catch (e: LinkageError) {
                AppLogger.log("Typesetting", "Native runtime unavailable", e)
                progress.fail(title, getString(R.string.typeset_failed))
            }
        }
        val cancellation = TranslationCancellationRegistry.register {
            if (job.isActive) {
                job.cancel()
                true
            } else false
        }
        job.invokeOnCompletion { cancellation.unregister() }
        return job
    }

    private fun launchTranslation(descriptor: TranslationTaskDescriptor, progress: TaskProgressWriter, taskId: String): Job? {
        val approval = descriptor.imageApproval
        if (approval == null || (approval.imagePlans.isNotEmpty() &&
                approval.sources.keys.toList() != descriptor.tasks.flatMap { it.imagePaths }.distinct()) ||
            approval.copy(sources = emptyMap()) != ImageUploadApproval.capture(appContainer.settingsStore, descriptor,
                appContainer.libraryPreferencesGateway)) {
            progress.fail(getString(R.string.translation_keepalive_title), getString(R.string.queue_route_changed))
            LibraryUiBridge.showToast(R.string.queue_route_changed)
            return null
        }
        val translationActionsCallback: (Boolean) -> Unit = { }
        val coordinator = applicationContext.appContainer.createFolderTranslationCoordinator(
            translationPipeline = applicationContext.appContainer.createTranslationPipeline(),
            ui = ServiceLibraryUiCallbacks(taskId),
            taskProgress = progress
        )
        val gate = TranslationPause(descriptor.recovery) { isCurrentPause ->
            coordinator.flushPendingProgress()
            withContext(Dispatchers.Main.immediate) {
                val run = translationQueue.state.value.active
                if (isCurrentPause() && run?.taskId == taskId && run.phase == QueuePhase.PAUSING) {
                    releaseLocalModelLease()
                    releaseWakeLock()
                    translationQueue.phase(taskId, QueuePhase.PAUSED)
                    progress.status(getString(R.string.queue_paused))
                }
            }
        }
        pauseGate = gate
        val evidence = translationQueue.state.value.active?.item?.languageEvidence
        val outcomes = com.manga.translate.translation.TaskOutcomes()
        progress.terminalDetail = { outcomes.describe(applicationContext, it) }
        val taskScope = CoroutineScope(serviceScope.coroutineContext + gate + outcomes +
            approval + (descriptor.retranslation ?: kotlin.coroutines.EmptyCoroutineContext) +
            (evidence ?: kotlin.coroutines.EmptyCoroutineContext))
        val tasks = descriptor.toFolderTasks()
        if (tasks.isEmpty()) {
            progress.fail(
                getString(R.string.translation_keepalive_title),
                getString(R.string.translation_failed)
            )
            return null
        }
        return when (descriptor.mode) {
            TranslationTaskPersistence.MODE_COLLECTION -> {
                val collectionFolder = descriptor.collectionFolderPath?.let(::File)
                if (collectionFolder == null || !collectionFolder.exists()) {
                    progress.fail(
                        getString(R.string.translation_keepalive_title),
                        getString(R.string.translation_failed)
                    )
                    return null
                }
                coordinator.translateCollection(
                    scope = taskScope,
                    collectionFolder = collectionFolder,
                    tasks = tasks,
                    onTranslateEnabled = translationActionsCallback
                )
            }
            TranslationTaskPersistence.MODE_BATCH -> {
                coordinator.translateBatch(
                    scope = taskScope,
                    tasks = tasks,
                    onTranslateEnabled = translationActionsCallback
                )
            }
            else -> {
                val first = tasks.first()
                coordinator.translateFolder(
                    scope = taskScope,
                    folder = first.folder,
                    images = first.images,
                    force = first.force,
                    fullTranslate = first.fullTranslate,
                    glossaryProcessingEnabled = first.glossaryProcessingEnabled,
                    useVlDirectTranslate = first.useVlDirectTranslate,
                    onlyTranslateBubbles = first.onlyTranslateBubbles,
                    language = first.language,
                    onTranslateEnabled = translationActionsCallback
                )
            }
        }
    }

    private fun showExportProgress(task: ExportKeepAliveTask) {
        cancelActionEnabled = false
        val writer = if (GlobalTaskProgressStore.state.value.taskId == task.id) TaskProgressWriter(task.id)
            else GlobalTaskProgressStore.begin(task.id, task.title, task.content, translationTask = false)
        writer.show(
            title = task.title,
            detail = task.content,
            progress = task.progress,
            total = task.total
        )
        startForeground(
            NOTIFICATION_ID,
            buildNotification(this, task.title, task.message, task.content, task.progress, task.total)
        )
    }

    private fun finishExportTask(task: ExportKeepAliveTask, failed: Boolean) {
        if (failed) {
            TaskProgressWriter(task.id).fail(task.title, task.content)
        } else {
            TaskProgressWriter(task.id).complete(task.title, task.content)
        }
        taskRegistry.foregroundExportTask?.let(::showExportProgress) ?: run {
            cancelActionEnabled = false
            clearModelErrorAttention(this)
            stopSelf()
        }
    }

    private fun releaseLocalModelLease() {
        localModelLease?.close()
        localModelLease = null
    }

    private fun ensureForegroundNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(this, manager)
    }

    private fun maybeNotifyTranslationFinished() {
        val terminalState = GlobalTaskProgressStore.state.value.takeIf {
            it.terminal && it.taskId == taskProgress?.taskId
        } ?: return
        showResultNotification(
            context = this,
            resultTitle = terminalState.detail.ifBlank {
                getString(R.string.translation_done)
            },
            taskLabel = currentTaskLabel.ifBlank {
                getString(R.string.translation_result_task_fallback_label)
            },
            isError = terminalState.error,
            isCanceled = terminalState.canceled
        )
    }

    companion object {
        private const val CHANNEL_ID = "translation_keepalive"
        private const val ALERT_CHANNEL_ID = "translation_alerts"
        private const val RESULT_CHANNEL_ID = "translation_results"
        private const val SUCCESS_RESULT_CHANNEL_ID = "translation_success_results"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_ID = 1002
        private const val RESULT_NOTIFICATION_ID = 1003
        private const val NOTIFICATION_REQUEST_CODE = 0
        private const val ALERT_NOTIFICATION_REQUEST_CODE = 2
        private const val RESULT_NOTIFICATION_REQUEST_CODE = 3
        private const val CANCEL_REQUEST_CODE = 1
        private const val WAKE_LOCK_TIMEOUT_MILLIS = 30 * 60 * 1000L
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_MESSAGE = "extra_message"
        private const val EXTRA_CONTENT = "extra_content"
        private val pendingTranslationTasks = PendingTranslationTasks()
        private const val EXTRA_TASK_ID = "extra_task_id"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_TOTAL = "extra_total"
        private const val EXTRA_FAILED = "extra_failed"
        private const val ACTION_CANCEL_TRANSLATION = "com.manga.translate.action.CANCEL_TRANSLATION"
        private const val ACTION_CONTINUE_QUEUE = "com.manga.translate.action.CONTINUE_QUEUE"
        private const val ACTION_PAUSE = "com.manga.translate.action.PAUSE"
        private const val ACTION_RESUME = "com.manga.translate.action.RESUME"
        private const val ACTION_START_TRANSLATION_TASK = "com.manga.translate.action.START_TRANSLATION_TASK"
        private const val ACTION_START_EXPORT_TASK = "com.manga.translate.action.START_EXPORT_TASK"
        private const val ACTION_UPDATE_EXPORT_TASK = "com.manga.translate.action.UPDATE_EXPORT_TASK"
        private const val ACTION_FINISH_EXPORT_TASK = "com.manga.translate.action.FINISH_EXPORT_TASK"

        /**
         * Asks the service to cancel the active translation task (same routing
         * as the notification cancel action). Safe to call when no translation
         * is running; also safe while the app is in the foreground only — a
         * background start would throw and is swallowed and logged here.
         */
        fun requestCancelTranslation(context: Context, taskId: String? = GlobalTaskProgressStore.state.value.taskId) {
            sendControl(context, ACTION_CANCEL_TRANSLATION, taskId)
        }

        internal fun pauseTranslation(context: Context, taskId: String, pause: Boolean) {
            sendControl(context, if (pause) ACTION_PAUSE else ACTION_RESUME, taskId)
        }

        internal fun continueQueue(context: Context) = sendControl(context, ACTION_CONTINUE_QUEUE, null)

        private fun sendControl(context: Context, command: String, taskId: String?) {
            runCatching {
                context.startService(
                    Intent(context, TranslationKeepAliveService::class.java).apply {
                        action = command
                        putExtra(EXTRA_TASK_ID, taskId)
                    }
                )
            }.onFailure {
                AppLogger.log("TranslationKeepAlive", "Failed to deliver translation control", it)
            }
        }

        const val EXTRA_OPEN_LIBRARY_TAB = "extra_open_library_tab"
        @Volatile
        private var cancelActionEnabled: Boolean = false

        fun startExportTask(
            context: Context,
            title: String,
            message: String,
            content: String
        ): String {
            val taskId = UUID.randomUUID().toString()
            val intent = Intent(context, TranslationKeepAliveService::class.java).apply {
                action = ACTION_START_EXPORT_TASK
                putExtra(EXTRA_TASK_ID, taskId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_CONTENT, content)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return taskId
        }

        fun updateExportProgress(
            context: Context,
            taskId: String,
            progress: Int,
            total: Int,
            content: String
        ) {
            sendExportTaskUpdate(context, taskId, content, progress, total)
        }

        fun finishExportTask(
            context: Context,
            taskId: String,
            failed: Boolean,
            content: String
        ) {
            context.startService(
                Intent(context, TranslationKeepAliveService::class.java).apply {
                    action = ACTION_FINISH_EXPORT_TASK
                    putExtra(EXTRA_TASK_ID, taskId)
                    putExtra(EXTRA_FAILED, failed)
                    putExtra(EXTRA_CONTENT, content)
                }
            )
        }

        private fun sendExportTaskUpdate(
            context: Context,
            taskId: String,
            content: String,
            progress: Int?,
            total: Int?
        ) {
            context.startService(
                Intent(context, TranslationKeepAliveService::class.java).apply {
                    action = ACTION_UPDATE_EXPORT_TASK
                    putExtra(EXTRA_TASK_ID, taskId)
                    putExtra(EXTRA_CONTENT, content)
                    progress?.let { putExtra(EXTRA_PROGRESS, it) }
                    total?.let { putExtra(EXTRA_TOTAL, it) }
                }
            )
        }

        fun notifyModelErrorNeedsAttention(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureAlertChannel(context, manager)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_OPEN_LIBRARY_TAB, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                ALERT_NOTIFICATION_REQUEST_CODE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(context.getString(R.string.model_response_failed_title))
                .setContentText(context.getString(R.string.model_error_attention_message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            manager.notify(ALERT_NOTIFICATION_ID, notification)
        }

        fun clearModelErrorAttention(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(ALERT_NOTIFICATION_ID)
        }

        internal fun startTranslationTask(
            context: Context,
            descriptor: TranslationTaskDescriptor,
            title: String = context.getString(R.string.translation_keepalive_title),
            message: String = context.getString(R.string.translation_keepalive_message),
            content: String = context.getString(R.string.translation_preparing)
        ) {
            val taskId = pendingTranslationTasks.put(descriptor)
            val intent = Intent(context, TranslationKeepAliveService::class.java).apply {
                action = ACTION_START_TRANSLATION_TASK
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_CONTENT, content)
                putExtra(EXTRA_TASK_ID, taskId)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (failure: Exception) {
                pendingTranslationTasks.take(taskId)
                AppLogger.log("TranslationKeepAlive", "Failed to start translation service", failure)
                val current = GlobalTaskProgressStore.state.value
                if (!current.running) {
                    GlobalTaskProgressStore.begin(taskId, title, content)
                        .fail(title, context.getString(R.string.translation_failed))
                    GlobalTaskProgressStore.release(taskId)
                }
            }
        }

        internal fun takePendingTranslationTask(intent: Intent): TranslationTaskDescriptor? =
            pendingTranslationTasks.take(intent.getStringExtra(EXTRA_TASK_ID))

        private fun notifyProgress(
            context: Context,
            title: String,
            message: String,
            content: String,
            progress: Int?,
            total: Int?
        ) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // onStartCommand creates the foreground channel before accepting a task.
            val notification = buildNotification(context, title, message, content, progress, total)
            manager.notify(NOTIFICATION_ID, notification)
        }

        private fun buildNotification(
            context: Context,
            title: String,
            message: String,
            content: String,
            progress: Int?,
            total: Int?
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_REQUEST_CODE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_upload)
                .setContentTitle(title)
                .setContentText(content)
                .setSubText(message)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
            if (cancelActionEnabled) {
                val cancelIntent = Intent(context, TranslationKeepAliveService::class.java).apply {
                    action = ACTION_CANCEL_TRANSLATION
                    val taskId = GlobalTaskProgressStore.state.value.taskId
                    putExtra(EXTRA_TASK_ID, taskId)
                    data = android.net.Uri.fromParts("manga-translate-cancel", taskId.orEmpty(), null)
                }
                val cancelPendingIntent = PendingIntent.getService(
                    context,
                    CANCEL_REQUEST_CODE,
                    cancelIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.translation_cancel_action),
                    cancelPendingIntent
                )
            }
            if (progress != null && total != null && total > 0) {
                builder.setProgress(total, progress.coerceAtMost(total), false)
            } else {
                builder.setProgress(0, 0, false)
            }
            return builder.build()
        }

        private fun showResultNotification(
            context: Context,
            resultTitle: String,
            taskLabel: String,
            isError: Boolean,
            isCanceled: Boolean
        ) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureResultChannel(context, manager)
            ensureSuccessResultChannel(context, manager)
            val pendingIntent = buildOpenLibraryPendingIntent(
                context = context,
                requestCode = RESULT_NOTIFICATION_REQUEST_CODE
            )
            val isSuccess = !isError && !isCanceled
            val icon = when {
                isError -> android.R.drawable.stat_notify_error
                isCanceled -> android.R.drawable.ic_menu_close_clear_cancel
                else -> android.R.drawable.stat_sys_upload_done
            }
            val category = when {
                isError -> NotificationCompat.CATEGORY_ERROR
                else -> NotificationCompat.CATEGORY_STATUS
            }
            val priority = when {
                isError || isSuccess -> NotificationCompat.PRIORITY_HIGH
                else -> NotificationCompat.PRIORITY_DEFAULT
            }
            val notification = NotificationCompat.Builder(
                context,
                if (isSuccess) SUCCESS_RESULT_CHANNEL_ID else RESULT_CHANNEL_ID
            )
                .setSmallIcon(icon)
                .setContentTitle(resultTitle)
                .setContentText(context.getString(R.string.translation_result_message, taskLabel))
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        context.getString(R.string.translation_result_message, taskLabel)
                    )
                )
                .setPriority(priority)
                .setCategory(category)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .apply {
                    if (isSuccess && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        setDefaults(Notification.DEFAULT_SOUND)
                    }
                }
                .build()
            manager.notify(RESULT_NOTIFICATION_ID, notification)
        }

        private fun buildOpenLibraryPendingIntent(
            context: Context,
            requestCode: Int
        ): PendingIntent {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_OPEN_LIBRARY_TAB, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun describeTaskLabel(context: Context, descriptor: TranslationTaskDescriptor): String {
            return when (descriptor.mode) {
                TranslationTaskPersistence.MODE_TYPESET, TranslationTaskPersistence.MODE_COLLECTION -> descriptor.collectionFolderPath
                    ?.let(::File)
                    ?.name
                    .orEmpty()
                TranslationTaskPersistence.MODE_BATCH -> context.getString(
                    R.string.translation_result_batch_task_label,
                    descriptor.tasks.map { it.folderPath }.distinct().size.coerceAtLeast(1)
                )
                else -> descriptor.tasks.firstOrNull()
                    ?.folderPath
                    ?.let(::File)
                    ?.name
                    .orEmpty()
            }.ifBlank {
                context.getString(R.string.translation_result_task_fallback_label)
            }
        }

        private fun ensureChannel(context: Context, manager: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.translation_keepalive_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }
        }

        private fun ensureResultChannel(context: Context, manager: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    RESULT_CHANNEL_ID,
                    context.getString(R.string.translation_result_channel),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                channel.setSound(null, null)
                manager.createNotificationChannel(channel)
            }
        }

        private fun ensureSuccessResultChannel(context: Context, manager: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    SUCCESS_RESULT_CHANNEL_ID,
                    context.getString(R.string.translation_success_result_channel),
                    NotificationManager.IMPORTANCE_HIGH
                )
                val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val audioAttributes = AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .build()
                channel.setSound(soundUri, audioAttributes)
                manager.createNotificationChannel(channel)
            }
        }

        private fun ensureAlertChannel(context: Context, manager: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    ALERT_CHANNEL_ID,
                    context.getString(R.string.model_error_attention_channel),
                    NotificationManager.IMPORTANCE_HIGH
                )
                manager.createNotificationChannel(channel)
            }
        }
    }
}
