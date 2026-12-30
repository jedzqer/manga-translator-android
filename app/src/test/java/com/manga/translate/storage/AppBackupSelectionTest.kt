package com.manga.translate.storage

import android.content.Context
import android.net.Uri
import com.manga.translate.di.appContainer
import com.manga.translate.settings.AiModelCatalogStore
import com.manga.translate.settings.SettingsStore
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppBackupSelectionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = AppBackupManager(context)
    private val library get() = File(context.getExternalFilesDir(null), "manga_library")
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test fun credentialsRequireOptInAndNeverFollowAnEndpointChange() = runBlocking {
        val store = SettingsStore(context)
        val settings = prefs(SettingsStore.PREFS_NAME)
        val uri = Uri.fromFile(File(context.cacheDir, "settings.zip"))
        val first = com.manga.translate.settings.ApiSettings("https://one.invalid", "original-secret", "model")
        store.save(first)
        assertFalse(settings.all.toString().contains(first.apiKey))
        manager.exportTo(uri)
        ZipFile(File(uri.path!!)).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                assertFalse(text.contains(first.apiKey))
                assertFalse(text.contains("vault:"))
            }
        }
        store.save(first.copy(apiKey = "updated-secret"))
        manager.importFrom(uri)
        assertEquals("updated-secret", store.load().apiKey)
        store.save(first.copy(apiUrl = "https://two.invalid"))
        manager.importFrom(uri)
        assertEquals("", store.load().apiKey)
        store.save(first)
        manager.exportTo(uri, AppBackupManager.ExportOptions(includeApiKeys = true))
        settings.edit().clear().commit()
        manager.importFrom(uri)
        assertEquals(first.apiKey, store.load().apiKey)
        assertFalse(settings.all.toString().contains(first.apiKey))
    }

    @Test fun oldAppOptInBackupSealsCredentialsInTheNewInstallation() = runBlocking {
        val secret = java.util.UUID.randomUUID().toString()
        val settings = SettingsStore.PREFS_NAME
        val profiles = SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME
        val uri = archive("old-settings.zip", mapOf(
            "backup_manifest.json" to """{"format":"manga_translate_backup","version":2}""",
            "preferences/$settings.json" to """{"version":1,"values":{
                "api_url":{"type":"string","value":"https://one.invalid"},
                "api_key":{"type":"string","value":"$secret"},
                "floating_api_url":{"type":"string","value":"https://two.invalid"}}}""",
            "files/$profiles" to """{"profiles":[{"name":"old","mainSettings":{
                "apiUrl":"https://one.invalid","apiKey":"$secret"}}]}"""
        ))
        manager.importFrom(uri)
        val store = SettingsStore(context)
        assertTrue(store.load().apiKey == secret)
        assertTrue(store.loadAiProviderProfilesState().profiles.single().mainSettings.apiKey == secret)
        assertEquals("", store.loadResolvedFloatingTranslateApiSettings().apiKey)
        assertFalse(prefs(settings).all.toString().contains(secret))
        assertFalse(context.filesDir.resolve(profiles).readText().contains(secret))
    }

    @Test fun portableArchiveOmitsEveryCredentialSourceAndCannotTransferAnIdToAnotherServer() = runBlocking {
        val settings = prefs(SettingsStore.PREFS_NAME)
        val endpoint = "https://user:private-value@one.invalid/v1?tenant=7&key=private-value"
        settings.edit().clear().putString("api_key", "private-value").putString("api_url", endpoint)
            .putString("ocr_api_key", "private-value").putString("ocr_secret_key", "private-value")
            .putString("floating_api_key", "private-value").putString("floating_api_url", endpoint)
            .putString("custom_request_parameters", """[{"key":"X-Auth","value":"private-value"}]""").commit()
        val store = SettingsStore(context)
        assertTrue(store.saveCurrentAsAiProviderProfile("legacy"))
        val provider = com.manga.translate.settings.AiProvider(id = "fixed", url = "https://one.invalid",
            key = "private-value", custom = listOf(com.manga.translate.settings.CustomRequestParameter("X-Key", "private-value")))
        store.aiCatalog.update { com.manga.translate.settings.AiModelCatalog(providers = listOf(provider)) }
        val staging = requireNotNull(context.appContainer.libraryRepository.beginFolderImport("unfinished")).folder
        File(staging, "page.png").writeText("private-value")
        val file = File(context.cacheDir, "portable.zip")
        manager.exportTo(Uri.fromFile(file))
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                assertFalse(entry.name.contains("credentials"))
                val raw = zip.getInputStream(entry).bufferedReader().readText()
                assertFalse(entry.name, raw.contains("private-value"))
                assertFalse(entry.name, raw.contains("vault:"))
                if (entry.name == "backup_manifest.json") {
                    assertEquals(4, org.json.JSONObject(raw).getInt("version"))
                    assertFalse(org.json.JSONObject(raw).getBoolean("includesApiKeys"))
                }
            }
        }
        store.aiCatalog.update { it.copy(providers = listOf(provider.copy(key = "local"))) }
        manager.importFrom(Uri.fromFile(file))
        assertEquals("local", store.aiCatalog.load().provider("fixed")!!.key)
        store.aiCatalog.update { it.copy(providers = listOf(provider.copy(url = "https://other.invalid"))) }
        manager.importFrom(Uri.fromFile(file))
        assertEquals("", store.aiCatalog.load().provider("fixed")!!.key)
    }

    private fun seed() {
        File(library, "chapter").mkdirs()
        File(library, "chapter/page.jpg").writeText("image")
        File(library, "chapter/page.json").writeText("saved translation")
        File(library, "chapter/page.ocr.json").writeText("ocr")
        File(library, "chapter/glossary.json").writeText("glossary")
        prefs("library_prefs").edit().putString("folder", "library setting").commit()
        prefs(ReadingProgressStore.PREFS_NAME).edit().putInt("page/chapter", 7).commit()
        prefs(SettingsStore.PREFS_NAME).edit().putString("test_setting", "saved setting").commit()
        File(context.filesDir, SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME).writeText("""{"profiles":[]}""")
        File(context.getDir("custom_fonts", Context.MODE_PRIVATE), "font.ttf").writeText("font")
    }

    @Test fun malformedCatalogIsRejectedBeforeRestoringAnyCategory() = runBlocking {
        seed()
        val settings = prefs(SettingsStore.PREFS_NAME)
        val archive = Uri.fromFile(File(context.cacheDir, "damaged.zip"))
        settings.edit().putString(AiModelCatalogStore.KEY, """{"providers":[]}""").commit()
        manager.exportTo(archive)
        library.deleteRecursively()
        val good = """{"providers":[],"models":[]}"""
        settings.edit().putString(AiModelCatalogStore.KEY, good).putString("test_setting", "current").commit()
        assertTrue(runCatching { manager.importFrom(archive) }.isFailure)
        assertEquals(good, settings.getString(AiModelCatalogStore.KEY, null))
        assertEquals("current", settings.getString("test_setting", null))
        assertFalse(File(library, "chapter/page.json").exists())
    }

    @Test
    fun allNonemptySelectionsExportOnlyTheirCategoriesAndRestoreIndependently() = runBlocking {
        listOf(
            AppBackupManager.ExportOptions(true, false),
            AppBackupManager.ExportOptions(false, true),
            AppBackupManager.ExportOptions()
        ).forEachIndexed { index, options ->
            seed()
            val archive = File(context.cacheDir, "selection-$index.zip")
            archive.delete()
            manager.exportTo(Uri.fromFile(archive), options)
            ZipFile(archive).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue(names.containsAll(listOf("backup_manifest.json", "backup_mtimes.json")))
                assertEquals(options.includeManga, "translations.jsonl" in names)
                assertEquals(options.includeManga, "manga_library/chapter/page.json" in names)
                assertEquals(options.includeManga, "preferences/library_prefs.json" in names)
                assertEquals(options.includeManga, "preferences/reading_progress.json" in names)
                assertEquals(options.includeSettings, "preferences/${SettingsStore.PREFS_NAME}.json" in names)
                assertEquals(options.includeSettings, "files/${SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME}" in names)
                assertEquals(options.includeSettings, "files/custom_fonts/font.ttf" in names)
            }
            library.deleteRecursively()
            val font = File(context.getDir("custom_fonts", Context.MODE_PRIVATE), "font.ttf")
            assertTrue(font.delete())
            prefs("library_prefs").edit().clear().putString("untouched", "library").commit()
            prefs(ReadingProgressStore.PREFS_NAME).edit().clear().putInt("page/chapter", 2).commit()
            prefs(SettingsStore.PREFS_NAME).edit().putString("test_setting", "current setting").commit()
            manager.importFrom(Uri.fromFile(archive))
            assertEquals(options.includeManga, File(library, "chapter/page.json").exists())
            assertEquals(options.includeSettings, font.exists())
            assertEquals(if (options.includeManga) 7 else 2,
                prefs(ReadingProgressStore.PREFS_NAME).getInt("page/chapter", 0))
            assertEquals(if (options.includeSettings) "saved setting" else "current setting",
                prefs(SettingsStore.PREFS_NAME).getString("test_setting", null))
            if (options.includeManga) {
                File(library, "chapter/page.json").writeText("new user translation")
                manager.importFrom(Uri.fromFile(archive))
                assertEquals("new user translation", File(library, "chapter/page.json").readText())
            } else {
                assertEquals("library", prefs("library_prefs").getString("untouched", null))
            }
        }
    }

    @Test
    fun legacyV2BackupWithoutReadingProgressStillImports() = runBlocking {
        seed()
        val full = File(context.cacheDir, "full-source.zip")
        manager.exportTo(Uri.fromFile(full), AppBackupManager.ExportOptions(includeApiKeys = true))
        val legacy = File(context.cacheDir, "legacy-v2.zip")
        ZipFile(full).use { source ->
            ZipOutputStream(legacy.outputStream()).use { target ->
                source.entries().asSequence()
                    .filter { it.name !in setOf("preferences/reading_progress.json", "translations.jsonl") }
                    .forEach { entry ->
                        target.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "backup_manifest.json") {
                            target.write("""{"format":"manga_translate_backup","version":2}""".toByteArray())
                        } else source.getInputStream(entry).use { it.copyTo(target) }
                        target.closeEntry()
                    }
            }
        }
        library.deleteRecursively()
        prefs(ReadingProgressStore.PREFS_NAME).edit().putInt("page/chapter", 3).commit()
        manager.importFrom(Uri.fromFile(legacy))
        assertEquals("saved translation", File(library, "chapter/page.json").readText())
        assertEquals(3, prefs(ReadingProgressStore.PREFS_NAME).getInt("page/chapter", 0))
    }

    @Test
    fun interruptedFileWriteLeavesNoPartialDestinationAndRetryRestoresOriginalBytes() = runBlocking {
        val chapter = File(library, "chapter").apply { mkdirs() }
        val image = File(chapter, "page.jpg")
        val translation = File(chapter, "page.json")
        val imageBytes = ByteArray(16_384) { it.toByte() }
        val translationBytes = """{"translation":"保存した翻訳"}""".toByteArray()
        image.writeBytes(imageBytes)
        translation.writeBytes(translationBytes)
        val archive = Uri.fromFile(File(context.cacheDir, "retry.zip"))
        manager.exportTo(archive, AppBackupManager.ExportOptions(true, false))
        assertTrue(library.deleteRecursively())

        val brokenManager = AppBackupManager(context) { temporary ->
            assertEquals(chapter, temporary.parentFile)
            object : FilterOutputStream(temporary.outputStream()) {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    out.write(bytes, offset, length / 2)
                    assertTrue(temporary.length() > 0L)
                    throw IOException("Injected interruption")
                }
            }
        }
        val failure = runCatching { brokenManager.importFrom(archive) }.exceptionOrNull()
        assertEquals("Injected interruption", failure?.message)
        assertFalse(image.exists())
        assertFalse(translation.exists())
        assertEquals(emptyList<String>(), chapter.list()!!.toList())

        assertEquals(2, manager.importFrom(archive).mangaFiles)
        assertArrayEquals(imageBytes, image.readBytes())
        assertArrayEquals(translationBytes, translation.readBytes())
        assertEquals(0, manager.importFrom(archive).mangaFiles)
    }

    private fun archive(name: String, entries: Map<String, String>): Uri {
        val file = File(context.cacheDir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, value) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return Uri.fromFile(file)
    }

    @Test fun stagingPrefixIsSafeForCreationRenameImportRestartAndRestore() = runBlocking {
        val repo = context.appContainer.libraryRepository
        val prefix = ".import-staging-"
        val original = requireNotNull(repo.createFolder(prefix + "book"))
        val folder = requireNotNull(repo.renameFolder(original, prefix + java.util.UUID.randomUUID()))
        val image = File(folder, "01.jpg").apply { writeText("image") }
        File(folder, "01.json").writeText("""{"bubbles":[{"text":"saved"}]}""")
        val store = context.appContainer.translationStore
        store.importFixture(folder)
        val staged = requireNotNull(repo.beginFolderImport(prefix + "import"))
        val imported = requireNotNull(staged.commit())
        val abandoned = requireNotNull(repo.beginFolderImport("unfinished"))
        val restarted = com.manga.translate.library.LibraryRepository(context)
        assertFalse(abandoned.folder.exists())
        assertTrue(restarted.listFolders().containsAll(listOf(imported, folder)))
        val uri = Uri.fromFile(File(context.cacheDir, "prefix.zip"))
        manager.exportTo(uri, AppBackupManager.ExportOptions(true, false))
        assertTrue(repo.deleteFolder(folder))
        manager.importFrom(uri)
        assertTrue(com.manga.translate.library.LibraryRepository(context).listFolders().contains(folder))
        assertEquals("image", image.readText())
        assertEquals("saved", store.load(image)?.bubbles?.single()?.translatedText)
    }

    @Test fun backupLimitsIncludeDirectoriesAndMetadata() {
        val budget = BackupBudget()
        repeat(100_000) { budget.entry() }
        budget.consume(8L * 1024 * 1024 * 1024 - 1)
        budget.consume(1)
        assertTrue(runCatching { budget.consume(1) }.exceptionOrNull() is BackupLimitExceeded)
        assertTrue(runCatching { budget.entry() }.exceptionOrNull() is BackupLimitExceeded)
    }

    @Test fun oldArchivesConvertPathsAndPagesWithoutReplacingLocalEdits() = runBlocking {
        val store = context.appContainer.translationStore
        val folder = File(library, "series/book")
        val image = File(folder, "01.jpg")
        val path = "/storage/old/Android/data/old.package/files/manga_library/series/book"
        for (version in 2..3) {
            val uri = archive("v$version.zip", mapOf(
                "backup_manifest.json" to """{"format":"manga_translate_backup","version":$version}""",
                "backup_mtimes.json" to """{"mtimes":{"series/book/01.json":10001}}""",
                "manga_library/series/book/01.jpg" to "image",
                "manga_library/series/book/01.json" to """{"bubbles":[{"text":"old"}]}""",
                "preferences/reading_progress.json" to
                    """{"version":1,"values":{"$path":{"type":"int","value":21}}}""",
                "preferences/library_prefs.json" to
                    """{"version":1,"values":{"translation_style_$path":{"type":"string","value":"my style"}}}"""
            ))
            folder.mkdirs()
            image.writeText("other")
            assertEquals(1, manager.importFrom(uri).conflicts)
            assertEquals("other", image.readText())
            assertFalse(store.contains(image))
            image.writeText("image")
            val restored = manager.importFrom(uri)
            assertEquals(0, restored.conflicts)
            assertEquals(0, restored.newImages)
            assertEquals(1, restored.restored)
            assertEquals(1, manager.importFrom(uri).retained)
            val result = requireNotNull(store.load(image))
            assertEquals("old", result.bubbles.single().translatedText)
            assertEquals(10001L, store.summaries(folder)[image.name]?.updatedAt)
            assertEquals(21, ReadingProgressStore(context).load(folder))
            assertEquals("my style", prefs("library_prefs").getString("folder:translation_style/series/book", null))
            store.save(image, result.copy(bubbles = listOf(result.bubbles.single().copy(translatedText = "local"))))
            manager.importFrom(uri)
            assertEquals("local", store.load(image)?.bubbles?.single()?.translatedText)
            assertTrue(store.delete(image))
        }
    }

    @Test fun databaseEditsWinOverRecoveryFilesAndBadV4IsRejectedBeforeCopy() = runBlocking {
        val store = context.appContainer.translationStore
        val folder = File(library, "book").apply { mkdirs() }
        val image = File(folder, "001.jpg").apply { writeText("image") }
        File(folder, "001.json").writeText("""{"bubbles":[{"text":"old"}]}""")
        store.importFixture(folder)
        val page = requireNotNull(store.load(image))
        fun edit(text: String) = store.save(image, page.copy(bubbles = listOf(page.bubbles.single().copy(translatedText = text))))
        edit("edited")
        val file = File(context.cacheDir, "database.zip")
        manager.exportTo(Uri.fromFile(file), AppBackupManager.ExportOptions(true, false))
        val entries = ZipFile(file).use { zip -> zip.entries().asSequence().associate {
            it.name to zip.getInputStream(it).bufferedReader().readText()
        } }
        val stream = entries.getValue("translations.jsonl")
        assertTrue(stream.contains("edited"))
        assertFalse(entries.getValue("preferences/reading_progress.json").contains("__data_schema"))
        assertTrue(context.appContainer.libraryRepository.deleteFolder(folder))
        for (bad in listOf(entries - "translations.jsonl", entries + ("translations.jsonl" to stream + stream),
            entries + ("translations.jsonl" to stream + "{}"), entries + ("preferences/reading_progress.json" to
                """{"version":1,"values":{"page/book":{"type":"int","value":"invalid"}}}"""))) {
            assertTrue(runCatching { manager.importFrom(archive("invalid.zip", bad)) }.isFailure)
            assertFalse(image.exists())
            assertFalse(store.contains(image))
        }
        folder.mkdirs()
        image.writeText("other")
        assertEquals(1, manager.importFrom(Uri.fromFile(file)).conflicts)
        assertEquals("other", image.readText())
        assertFalse(store.contains(image))
        assertEquals(1, manager.importFrom(archive("unknown.zip", entries - "manga_library/book/001.jpg")).conflicts)
        image.writeText("image")
        assertEquals(0, manager.importFrom(Uri.fromFile(file)).conflicts)
        assertEquals("edited", store.load(image)?.bubbles?.single()?.translatedText)
        edit("newer")
        manager.importFrom(Uri.fromFile(file))
        assertEquals("newer", store.load(image)?.bubbles?.single()?.translatedText)
    }

    @Test
    fun emptySelectionDoesNotTouchDestination() = runBlocking {
        val archive = File(context.cacheDir, "empty-selection.zip").apply { writeText("existing") }
        val failure = runCatching {
            manager.exportTo(Uri.fromFile(archive), AppBackupManager.ExportOptions(false, false))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("existing", archive.readText())
    }
}
