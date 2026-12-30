package com.manga.translate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.settings.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CredentialVaultTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun pruneOnlyAfterCompletePublicationAndReadableInventory() {
        val dir = context.noBackupFilesDir.resolve("credentials")
        val store = SettingsStore(context)
        val first = AiProvider(id = "first", url = "https://one.example", key = "one")
        store.aiCatalog.update { AiModelCatalog(providers = listOf(first)) }
        val old = dir.listFiles()!!.single()
        store.aiCatalog.update { it.saveProvider(first.id, first.copy(key = "two")) }
        assertFalse(old.exists())
        val replacement = dir.listFiles()!!.single()
        CredentialVault.beginRestore()
        try {
            store.aiCatalog.update { AiModelCatalog() }
            assertTrue(replacement.exists())
        } finally { CredentialVault.endRestore() }
        CredentialVault(context) { error("temporarily unavailable") }.prune(context)
        assertTrue(replacement.exists())
        val profiles = context.filesDir.resolve(SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)
        profiles.writeText("{")
        store.aiCatalog.update { it }
        assertTrue(replacement.exists())
        profiles.delete()
        store.aiCatalog.update { it }
        assertFalse(replacement.exists())
    }

    @Test fun malformedProfilesStayIntactAndDoNotGetShadowedByAutomaticCatalogMigration() {
        val file = context.filesDir.resolve(SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)
        val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        val bad = listOf("", "{", """{"version":99,"profiles":[]}""", """{"profiles":[{}]}""")
        for (raw in bad) {
            file.writeText(raw)
            val store = SettingsStore(context)
            store.aiCatalog.load()
            assertFalse(prefs.contains(AiModelCatalogStore.KEY))
            assertFalse(store.saveCurrentAsAiProviderProfile("replacement"))
            assertEquals(raw, file.readText())
        }
        file.writeText("""{"version":${SettingsStore.PROVIDER_PROFILES_VERSION},"profiles":[]}""")
        SettingsStore(context).aiCatalog.load()
        assertTrue(prefs.contains(AiModelCatalogStore.KEY))
    }

    @Test fun failedPreferenceCommitRestoresThePreviousReferenceAndConfiguration() {
        val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        val store = SettingsStore(context)
        store.save(ApiSettings("https://one.invalid", "retained", "model"))
        val before = prefs.all
        val failing = object : android.content.SharedPreferences.Editor by prefs.edit() {
            override fun commit(): Boolean {
                prefs.edit().clear().putString("api_key", "").commit()
                return false
            }
        }
        assertTrue(runCatching { prefs.commitOrRestore(failing) }.isFailure)
        assertEquals(before, prefs.all)
        assertEquals("retained", SettingsStore(context).load().apiKey)
    }

    @Test fun explicitlyClearedKeysStayClearedAfterRestart() {
        val store = SettingsStore(context)
        val first = AiProvider(id = "first", url = "https://one.example", key = "one")
        store.aiCatalog.update { AiModelCatalog(providers = listOf(first)) }
        store.aiCatalog.update { it.saveProvider(first.id, first.copy(key = "")) }
        assertEquals("", SettingsStore(context).aiCatalog.load().provider(first.id)?.key)
    }

    @Test fun scopedRecordsRejectWrongProviderAndSurviveTemporaryKeyFailure() {
        val source = TestCredentialKeySource()
        val vault = CredentialVault(context, source)
        val scope = CredentialFields.scope("p1", "https://one.example", "chat")
        val ref = vault.seal(scope, "only-for-one")
        assertTrue(runCatching { vault.open(scope.replace("p1", "p2"), ref) }.isFailure)
        assertTrue(runCatching { vault.open(scope.replace("one", "two"), ref) }.isFailure)
        assertTrue(runCatching { CredentialVault(context) { error("locked") }.open(scope, ref) }.isFailure)
        assertEquals("only-for-one", vault.open(scope, ref))
    }

    @Test fun unavailableRecordIsPreservedWhenEditingAnUnrelatedProviderAndRetriedOnRead() {
        val first = AiProvider(id = "first", url = "https://one.example", key = "one")
        val second = AiProvider(id = "second", url = "https://two.example", key = "two")
        val store = SettingsStore(context)
        store.aiCatalog.update { AiModelCatalog(providers = listOf(first, second)) }
        val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        val ref = org.json.JSONObject(prefs.getString(AiModelCatalogStore.KEY, null)!!)
            .getJSONArray("providers").getJSONObject(0).getString("key")
        val record = context.noBackupFilesDir.resolve("credentials").resolve(ref.substringAfterLast(':'))
        val bytes = record.readBytes()
        record.writeBytes(ByteArray(0))
        val reopened = SettingsStore(context).aiCatalog
        assertEquals("", reopened.load().provider(first.id)?.key)
        assertEquals("two", reopened.load().provider(second.id)?.key)
        reopened.update { it.saveProvider(second.id, second.copy(key = "updated")) }
        assertTrue(prefs.getString(AiModelCatalogStore.KEY, null)!!.contains(ref))
        record.writeBytes(bytes)
        assertEquals("one", reopened.load().provider(first.id)?.key)
        assertEquals("updated", reopened.load().provider(second.id)?.key)
    }
}
