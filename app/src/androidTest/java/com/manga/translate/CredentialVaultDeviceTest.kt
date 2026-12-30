package com.manga.translate

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.settings.CredentialFields
import com.manga.translate.settings.CredentialVault
import com.manga.translate.settings.DeviceKey
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.SettingsStoreStorage
import com.manga.translate.storage.AppBackupManager
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only the generated alias, preferences and test directory are ever modified. */
class CredentialVaultDeviceTest {
    @Test fun sealReopenExportAndLoseKey() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        check(app.packageName.endsWith(".qa"))
        val id = "credential-test-" + UUID.randomUUID()
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        check(!keys.containsAlias(id))
        val root = File(app.cacheDir, id)
        check(root.mkdir())
        val isolated = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root.resolve("files").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File = root.resolve("no_backup").apply { mkdirs() }
            override fun getExternalFilesDir(type: String?): File = root.resolve("external").apply { mkdirs() }
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                check(name == SettingsStore.PREFS_NAME)
                return app.getSharedPreferences(id, Context.MODE_PRIVATE)
            }
        }
        fun reopen() = SettingsStoreStorage(isolated, CredentialVault(isolated, DeviceKey(id)))
        try {
            val secret = UUID.randomUUID().toString()
            val endpoint = "https://provider.invalid/v1"
            val prefs = isolated.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
            val first = reopen()
            val scope = CredentialFields.legacyScope(SettingsStore.KEY_API_KEY) { if (it == SettingsStore.KEY_API_URL) endpoint else "" }
            assertTrue(prefs.edit().putString(SettingsStore.KEY_API_URL, endpoint)
                .putString(SettingsStore.KEY_API_KEY, first.vault.seal(scope, secret)).commit())
            val profile = isolated.filesDir.resolve(SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)
            val config = JSONObject().put("apiUrl", endpoint).put("apiKey", secret)
            val item = JSONObject().put("name", "isolated").put("mainSettings", config)
            profile.writeText(JSONObject().put("profiles", JSONArray().put(item)).also { CredentialFields.profiles(it, first.vault::seal) }.toString())

            assertTrue(keys.containsAlias(id))
            assertNull(keys.getKey(id, null).encoded)
            assertEquals(secret, first.readCredential(SettingsStore.KEY_API_KEY))
            val ref = prefs.getString(SettingsStore.KEY_API_KEY, null)!!
            assertTrue(CredentialVault.isReference(ref))
            assertFalse(profile.readText().contains(secret))
            val files = isolated.noBackupFilesDir.resolve("credentials").listFiles()!!
            assertEquals(2, files.size)
            assertTrue(files.none { it.readBytes().toString(Charsets.UTF_8).contains(secret) })
            val second = reopen()
            assertEquals(secret, second.readCredential(SettingsStore.KEY_API_KEY))
            val profiles = JSONObject(profile.readText())
            CredentialFields.profiles(profiles, second.vault::open)
            assertEquals(secret, profiles.getJSONArray("profiles").getJSONObject(0)
                .getJSONObject("mainSettings").getString("apiKey"))

            suspend fun checkDefaultExport() {
                val file = root.resolve("settings.zip")
                AppBackupManager(isolated).exportTo(Uri.fromFile(file), AppBackupManager.ExportOptions(includeManga = false))
                ZipFile(file).use { zip ->
                    assertNotNull(zip.getEntry("preferences/" + SettingsStore.PREFS_NAME + ".json"))
                    assertNotNull(zip.getEntry("files/" + profile.name))
                    zip.entries().asSequence().forEach { entry ->
                        assertFalse(entry.name.contains("credentials"))
                        val data = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                        assertFalse(data.contains(secret))
                        assertFalse(data.contains("vault:"))
                    }
                }
            }
            checkDefaultExport()
            keys.deleteEntry(id)
            val unavailable = reopen()
            assertEquals("", unavailable.readCredential(SettingsStore.KEY_API_KEY))
            assertEquals(ref, prefs.getString(SettingsStore.KEY_API_KEY, null))
            assertFalse(unavailable.canMigrateCatalog)
            assertTrue(files.all { it.isFile })
            checkDefaultExport()
            assertFalse(keys.containsAlias(id))
        } finally {
            try {
                if (keys.containsAlias(id)) keys.deleteEntry(id)
            } finally {
                app.deleteSharedPreferences(id)
                check(root.deleteRecursively())
            }
        }
    }
}
