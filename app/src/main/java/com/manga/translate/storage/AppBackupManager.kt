package com.manga.translate.storage

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.manga.translate.di.appContainer
import com.manga.translate.platform.AppLogger
import com.manga.translate.rendering.BubbleFontResolver
import com.manga.translate.settings.AiModelCatalogStore
import com.manga.translate.settings.CredentialFields
import com.manga.translate.settings.CredentialTransform
import com.manga.translate.settings.CredentialVault
import com.manga.translate.settings.BackupSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.storage.BackupPreferences.replace
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

/** Creates a portable, lossless backup of the library and app preferences. */
class AppBackupManager internal constructor(
    private val context: Context,
    private val openRestoreOutput: (File) -> OutputStream
) {
    constructor(context: Context) : this(context, { FileOutputStream(it) })

    private val vault = CredentialVault(context)
    private val settings get() = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val fonts get() = context.getDir("custom_fonts", Context.MODE_PRIVATE)
    private val localProfiles get() = File(context.filesDir, SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)

    data class ImportResult(val mangaFiles: Int, val preferenceFiles: Int, val conflicts: Int = 0,
        val newImages: Int = 0, val restored: Int = 0, val retained: Int = 0, val settingsRestored: Boolean = false)

    data class ExportOptions(
        val includeManga: Boolean = true,
        val includeSettings: Boolean = true,
        val includeApiKeys: Boolean = false
    ) {
        val hasSelection: Boolean get() = includeManga || includeSettings
    }

    suspend fun exportTo(uri: Uri, options: ExportOptions = ExportOptions()): Int = withContext(Dispatchers.IO) {
        require(options.hasSelection) { "Select at least one backup category" }
        LimitedBackupZip(null).use { writeArchive(it, options) }
        context.contentResolver.openOutputStream(uri)?.use { output ->
            LimitedBackupZip(output.buffered()).use { writeArchive(it, options) }
        } ?: error("Unable to open backup destination")
        1
    }

    private suspend fun writeArchive(zip: LimitedBackupZip, options: ExportOptions) {
        val ioScope = kotlinx.coroutines.currentCoroutineContext()
        addBytes(
            zip,
            "backup_manifest.json",
            JSONObject().put("format", BACKUP_FORMAT).put("version", BACKUP_VERSION)
                .put("includesManga", options.includeManga)
                .put("includesSettings", options.includeSettings)
                .put("includesApiKeys", options.includeSettings && options.includeApiKeys)
                .toString().toByteArray()
        )
        val mtimes = LinkedHashMap<String, Long>()
        if (options.includeManga) {
            TranslationBackup.export(context.appContainer.translationStore, zip) { ioScope.ensureActive() }
            addDirectory(zip, LibraryPaths(context).root, MANGA_LIBRARY_ROOT) { path, file ->
                mtimes[path.removePrefix("$MANGA_LIBRARY_ROOT/")] = file.lastModified()
            }
            addPreferences(zip, BackupPreferences.LIBRARY)
            addPreferences(zip, ReadingProgressStore.PREFS_NAME)
        }
        addBytes(zip, MTIMES_ENTRY, mtimesJson(mtimes))
        if (options.includeSettings) {
            val export: CredentialTransform = if (options.includeApiKeys) vault::open else { _, _ -> "" }
            val root = preferencesJson(settings)
            val values = root.getJSONObject("values")
            CredentialFields.preferences(values, export)
            if (!options.includeApiKeys) BackupPrivacy.scrubSettings(values)
            addBytes(zip, "preferences/${SettingsStore.PREFS_NAME}.json", root.toString().toByteArray())
            if (localProfiles.isFile) {
                val profiles = JSONObject(localProfiles.readText())
                CredentialFields.profiles(profiles, export)
                if (!options.includeApiKeys) BackupPrivacy.scrubProfiles(profiles)
                addBytes(zip, "files/${localProfiles.name}", profiles.toString().toByteArray())
            }
            for (name in BubbleFontResolver.listUploadedFonts(context)) {
                addFile(zip, File(fonts, name), "files/custom_fonts/$name")
            }
        }
    }

    suspend fun importFrom(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val ioScope = this
        val staging = File(context.cacheDir, "backup_import_${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Unable to create backup staging directory")
        val budget = BackupBudget()
        var committed = false
        CredentialVault.beginRestore()
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        budget.entry()
                        // Cooperative cancellation: an aborted import must
                        // stop between entries instead of after the whole zip.
                        yield()
                        val safeName = validateEntry(entry.name)
                        val target = File(staging, safeName)
                        if (entry.isDirectory) {
                            require(zip.read() == -1) { "Unexpected directory payload" }
                            target.mkdirs()
                        } else {
                            require(!target.exists()) { "Duplicate backup entry" }
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { output ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count <= 0) break
                                    budget.consume(count.toLong())
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("Unable to open backup source")

            val manifest = File(staging, "backup_manifest.json")
            require(manifest.isFile) { "Backup is missing its manifest" }
            val json = JSONObject(manifest.readText())
            val version = json.opt("version")
            require(json.opt("format") == BACKUP_FORMAT && version is Int && version in 2..BACKUP_VERSION) {
                "Unsupported backup format"
            }
            val legacy = version < BACKUP_VERSION
            val stagedManga = File(staging, MANGA_LIBRARY_ROOT)
            val translations = File(staging, TranslationBackup.ENTRY)
            val profiles = File(staging, "files/${SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME}")
            val stagedFonts = File(staging, "files/custom_fonts")
            val preferences = BackupPreferences.names.mapNotNull { name ->
                val file = File(staging, "preferences/$name.json")
                if (file.isFile) name to JSONObject(file.readText()) else null
            }.toMap()
            val keyless = if (legacy) {
                require(!translations.exists())
                version == 3
            } else {
                val manga = requireNotNull(json.opt("includesManga") as? Boolean)
                val settings = requireNotNull(json.opt("includesSettings") as? Boolean)
                val keys = requireNotNull(json.opt("includesApiKeys") as? Boolean)
                require(manga || settings)
                require(manga == translations.isFile && (manga || !stagedManga.exists()))
                require(manga == (BackupPreferences.LIBRARY in preferences))
                require(manga == (ReadingProgressStore.PREFS_NAME in preferences))
                require(settings == (SettingsStore.PREFS_NAME in preferences))
                require(settings || (!keys && !profiles.exists() && !stagedFonts.exists()))
                !keys
            }
            val restoreManga = stagedManga.isDirectory || translations.isFile
            val mtimes = if (restoreManga) parseMtimesFile(File(staging, MTIMES_ENTRY)) else emptyMap()
            if (legacy && restoreManga) {
                TranslationBackup.convertLegacy(stagedManga, mtimes, translations) { ioScope.ensureActive() }
            }
            if (restoreManga) TranslationBackup.validate(translations) { ioScope.ensureActive() }
            val values = preferences[SettingsStore.PREFS_NAME]?.getJSONObject("values")
            if (values?.has(AiModelCatalogStore.KEY) == true) {
                val entry = values.getJSONObject(AiModelCatalogStore.KEY)
                require(entry.opt("type") == "string")
                AiModelCatalogStore.readCatalog(requireNotNull(entry.opt("value") as? String))
            }

            if (values != null || profiles.isFile) {
                val restore = restoreCredentials(keyless, values != null, profiles.isFile)
                if (values != null) CredentialFields.preferences(values, restore)
                if (profiles.isFile) {
                    val root = JSONObject(profiles.readText())
                    CredentialFields.profiles(root, restore)
                    BackupSettings.upgradeProfiles(root)
                    profiles.writeText(root.toString())
                }
            }
            val decoded = preferences.mapValues { (name, root) ->
                val raw = decodePreferences(root)
                val data = if (legacy) BackupPreferences.upgrade(name, raw) else raw
                when (name) {
                    BackupPreferences.LIBRARY -> BackupLibraryPreferences.validateLibrary(data)
                    ReadingProgressStore.PREFS_NAME -> BackupLibraryPreferences.validateProgress(data)
                }
                data
            }
            var mangaCount = 0
            var counts = TranslationBackup.Counts()
            var newImages = 0
            if (restoreManga) {
                val store = context.appContainer.translationStore
                val destination = LibraryPaths(context).root
                val copiedFiles = mutableListOf<File>()
                val copiedDirs = mutableListOf<File>()
                try {
                    if (stagedManga.isDirectory) {
                        mangaCount = copyTree(stagedManga, destination, copiedFiles, copiedDirs) { ioScope.ensureActive() }
                    }
                    newImages = copiedFiles.count { com.manga.translate.platform.ImageFileSupport.isSupportedSourceImageFileName(it.name) }
                    counts = TranslationBackup.restore(store, translations, stagedManga, destination) { ioScope.ensureActive() }
                } finally {
                    restoreMtimes(destination, mtimes, copiedFiles, copiedDirs)
                    copiedFiles.asSequence().mapNotNull { it.parentFile }.distinct().forEach(store.shelf::invalidate)
                }
            }
            var preferenceCount = 0
            if (values != null || profiles.isFile) {
                com.manga.translate.settings.TextFallbackStore(context).revokeAll()
            }
            decoded.forEach { (name, data) ->
                context.getSharedPreferences(name, Context.MODE_PRIVATE).replace(data)
                preferenceCount++
            }
            if (profiles.isFile) {
                restoreFile(profiles, File(context.filesDir, profiles.name), overwrite = true) {
                    ioScope.ensureActive()
                }
                preferenceCount++
            }
            if (stagedFonts.isDirectory) {
                preferenceCount += copyTree(stagedFonts, fonts) {
                    ioScope.ensureActive()
                }
            }
            committed = values != null || profiles.isFile
            ImportResult(mangaCount, preferenceCount, counts.conflicts, newImages, counts.restored, counts.retained, committed)
        } finally {
            synchronized(CredentialFields) {
                CredentialVault.endRestore()
                if (committed) vault.prune(context)
            }
            staging.deleteRecursively()
        }
    }

    private fun restoreCredentials(keyless: Boolean, hasSettings: Boolean, hasProfiles: Boolean): CredentialTransform {
        if (!keyless) return vault::seal
        val existing = mutableMapOf<String, String>()
        val capture: CredentialTransform = { scope, value ->
            if (value.isNotBlank() && JSONArray(scope).getString(1).isNotBlank()) {
                require(existing.put(scope, value) == null)
            }
            value
        }
        if (hasSettings) CredentialFields.preferences(preferencesJson(settings).getJSONObject("values"), capture)
        if (hasProfiles && localProfiles.isFile) CredentialFields.profiles(JSONObject(localProfiles.readText()), capture)
        return { scope, value ->
            require(value.isEmpty())
            val local = existing[scope].orEmpty()
            if (CredentialVault.isReference(local)) local else vault.seal(scope, local)
        }
    }

    private fun addPreferences(zip: LimitedBackupZip, name: String) {
        addBytes(zip, "preferences/$name.json", preferencesJson(
            context.getSharedPreferences(name, Context.MODE_PRIVATE)
        ).toString().toByteArray())
    }

    private fun preferencesJson(prefs: SharedPreferences): JSONObject {
        val values = JSONObject()
        BackupPreferences.portable(prefs.all).forEach { (key, value) ->
            val item = JSONObject()
            when (value) {
                is Boolean -> item.put("type", "boolean").put("value", value)
                is Int -> item.put("type", "int").put("value", value)
                is Long -> item.put("type", "long").put("value", value)
                is Float -> item.put("type", "float").put("value", value.toDouble())
                is String -> item.put("type", "string").put("value", value)
                is Set<*> -> item.put("type", "string_set").put("value", JSONArray(value.filterIsInstance<String>()))
                else -> return@forEach
            }
            values.put(key, item)
        }
        return JSONObject().put("version", 1).put("values", values)
    }

    private fun decodePreferences(root: JSONObject): Map<String, Any?> = buildMap {
        require(root.opt("version") == 1)
        val values = root.getJSONObject("values")
        for (key in values.keys()) {
            val item = values.getJSONObject(key)
            val value = item.get("value")
            val decoded = when (item.get("type")) {
                "boolean" -> value as? Boolean
                "int" -> value as? Int
                "long" -> if (value is Long || value is Int) (value as Number).toLong() else null
                "float" -> (value as? Number)?.toFloat()?.takeIf { it.isFinite() }
                "string" -> value as? String
                "string_set" -> buildSet {
                    require(value is JSONArray)
                    for (index in 0 until value.length()) add(requireNotNull(value.get(index) as? String))
                }
                else -> null
            }
            put(key, requireNotNull(decoded) { "Invalid preference value" })
        }
    }

    /**
     * Restores original timestamps for entries copied by this import.
     *
     * OCR cache validity uses the source image's lastModified/size fingerprint.
     * Preserve timestamps so restored OCR caches remain usable. Saved translations
     * are user data and are read independently of source fingerprints.
     */
    private fun restoreMtimes(
        destinationRoot: File,
        mtimes: Map<String, Long>,
        copiedFiles: List<File>,
        copiedDirs: List<File>
    ) {
        val failures = applyMtimes(destinationRoot, copiedFiles, copiedDirs, mtimes)
        AppLogger.log(
            TAG,
            "Restored library timestamps (files=${copiedFiles.size}, dirs=${copiedDirs.size}, failures=$failures)"
        )
    }

    internal fun applyMtimes(
        destinationRoot: File,
        copiedFiles: List<File>,
        copiedDirs: List<File>,
        mtimes: Map<String, Long>
    ): Int {
        var failures = 0
        for (file in copiedFiles) {
            val millis = mtimes[file.relativeTo(destinationRoot).invariantSeparatorsPath] ?: continue
            if (!setLastModifiedVerified(file, millis)) failures++
        }
        // Directories must be restored last: copying entries into them bumps
        // their timestamps, while setting a file's mtime never touches the parent.
        for (dir in copiedDirs) {
            val millis = mtimes[dir.relativeTo(destinationRoot).invariantSeparatorsPath] ?: continue
            if (!setLastModifiedVerified(dir, millis)) failures++
        }
        return failures
    }

    private fun setLastModifiedVerified(file: File, millis: Long): Boolean {
        // Some filesystems (e.g. FAT) silently truncate timestamps; verify so
        // affected entries are reported instead of silently breaking fingerprints.
        return file.setLastModified(millis) && file.lastModified() == millis
    }

    internal fun mtimesJson(mtimes: Map<String, Long>): ByteArray {
        val values = JSONObject()
        mtimes.forEach { (path, millis) -> values.put(path, millis) }
        return JSONObject().put("mtimes", values).toString().toByteArray()
    }

    /** The timestamps manifest accompanies library files in all supported backup versions. */
    internal fun parseMtimesFile(file: File): Map<String, Long> {
        val values = requireNotNull(JSONObject(file.readText()).optJSONObject("mtimes")) {
            "Invalid mtimes manifest"
        }
        require(values.length() <= BackupBudget.MAX_ENTRIES) { "mtimes manifest too large" }
        return buildMap<String, Long> {
            values.keys().forEach { key ->
                // Manifest is self-generated; reject anything that is not a clean
                // relative path so timestamps can never escape the library root.
                require(runCatching { validateEntry(key) }.getOrNull() == key) {
                    "Invalid mtime path: $key"
                }
                val value = requireNotNull(values.opt(key) as? Number) {
                    "Invalid mtime value for $key"
                }
                put(key, value.toLong())
            }
        }
    }

    private suspend fun addDirectory(
        zip: LimitedBackupZip,
        directory: File,
        root: String,
        onEntry: (path: String, file: File) -> Unit
    ) {
        if (!directory.isDirectory) return
        val files = directory.listFiles() ?: throw IOException("Unable to enumerate library")
        files.forEach { file ->
            // Cooperative cancellation: an aborted export must stop between
            // entries instead of after the whole library.
            yield()
            val path = "$root/${file.name}"
            onEntry(path, file)
            if (file.isDirectory) {
                zip.putNextEntry(ZipEntry("$path/"))
                zip.closeEntry()
                addDirectory(zip, file, path, onEntry)
            } else addFile(zip, file, path)
        }
    }

    private fun addFile(zip: LimitedBackupZip, file: File, path: String) {
        zip.putNextEntry(ZipEntry(path))
        zip.writeFile(file)
        zip.closeEntry()
    }

    private fun addBytes(zip: LimitedBackupZip, path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun validateEntry(name: String): String {
        val normalized = name.replace('\\', '/').trimEnd('/')
        require(LibraryPaths.isRelativePath(normalized)) { "Invalid backup path" }
        return normalized
    }

    internal fun copyTree(
        source: File,
        destination: File,
        copiedFiles: MutableList<File>? = null,
        copiedDirs: MutableList<File>? = null,
        checkCancelled: () -> Unit = {}
    ): Int {
        checkCancelled()
        if (source.isDirectory) {
            val created = !destination.exists()
            if (!destination.mkdirs() && !destination.isDirectory) throw IOException("Cannot create restore folder")
            if (created) copiedDirs?.add(destination)
            val files = source.listFiles() ?: throw IOException("Unable to enumerate staged files")
            return files.sumOf {
                copyTree(it, File(destination, it.name), copiedFiles, copiedDirs, checkCancelled)
            }
        }
        // Preserve files already present in the library, especially translated JSON.
        if (!restoreFile(source, destination, overwrite = false, checkCancelled)) return 0
        copiedFiles?.add(destination)
        return 1
    }

    private fun restoreFile(
        source: File,
        destination: File,
        overwrite: Boolean,
        checkCancelled: () -> Unit
    ): Boolean {
        if (!overwrite && destination.exists()) return false
        val directory = destination.absoluteFile.parentFile ?: throw IOException("Missing restore directory")
        directory.mkdirs()
        val temporary = File.createTempFile(".backup-", ".tmp", directory)
        try {
            source.inputStream().use { input ->
                openRestoreOutput(temporary).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            synchronized(restoreCommitLock) {
                checkCancelled()
                if (!overwrite && destination.exists()) return false
                if (overwrite) {
                    replaceFileAtomically(temporary, destination)
                } else if (!temporary.renameTo(destination)) {
                    throw IOException("Unable to restore ${destination.name}")
                }
            }
            return true
        } finally {
            temporary.delete()
        }
    }

    companion object {
        private val restoreCommitLock = Any()
        private const val TAG = "Backup"
        private const val BACKUP_FORMAT = "manga_translate_backup"
        private const val BACKUP_VERSION = 4
        private const val MANGA_LIBRARY_ROOT = "manga_library"
        private const val MTIMES_ENTRY = "backup_mtimes.json"
    }
}
