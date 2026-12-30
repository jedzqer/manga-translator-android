package com.manga.translate.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.ServiceLoader
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun interface CredentialKeySource {
    fun key(create: Boolean): SecretKey
}

internal class DeviceKey(private val alias: String) : CredentialKeySource {
    @Synchronized override fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create && !store.containsAlias(alias))
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }
}

/** Immutable records. Publish the reference only after sync and authenticated readback. */
internal class CredentialVault(context: Context, private val source: CredentialKeySource = defaultSource) {
    private val dir = File(context.noBackupFilesDir, "credentials")

    fun seal(scope: String, value: String): String {
        if (value.isEmpty()) return ""
        require(!isReference(value))
        val id = UUID.randomUUID().toString()
        val ref = PREFIX + id
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, source.key(true))
        cipher.updateAAD((ref + scope).toByteArray())
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray())
        dir.mkdirs()
        val target = File(dir, id)
        target.outputStream().use { it.write(bytes); it.fd.sync() }
        check(open(scope, ref) == value)
        return ref
    }

    fun open(scope: String, value: String): String {
        if (!isReference(value)) return value
        val bytes = File(dir, value.removePrefix(PREFIX)).readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, source.key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD((value + scope).toByteArray())
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    /** Validate every live reference under the publication lock before deleting anything. */
    fun prune(context: Context): Unit = synchronized(CredentialFields) {
        if (restores != 0) return
        try {
            val files = dir.listFiles() ?: return
            if (files.isEmpty()) return
            val live = mutableSetOf<String>()
            val collect: CredentialTransform = { scope, value ->
                if (value.startsWith("vault:")) {
                    require(isReference(value))
                    open(scope, value)
                    live += value.removePrefix(PREFIX)
                }
                value
            }
            val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
            val values = prefs.all
            fun read(key: String) = if (key in values) values[key] as String else ""
            for (key in CredentialFields.legacy.keys) collect(CredentialFields.legacyScope(key, ::read), read(key))
            if (AiModelCatalogStore.KEY in values) {
                val raw = read(AiModelCatalogStore.KEY)
                AiModelCatalogStore.readCatalog(raw)
                CredentialFields.catalog(org.json.JSONObject(raw), collect)
            }
            val name = SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME
            val entries = checkNotNull(context.filesDir.list())
            check(entries.none { it.startsWith("$name.") })
            if (name in entries) {
                CredentialFields.profiles(org.json.JSONObject(File(context.filesDir, name).readText()), collect)
            }
            source.key(false)
            for (file in files) {
                if (file.name !in live && isReference(PREFIX + file.name) && file.isFile) file.delete()
            }
        } catch (_: Exception) {
            // Missing references or an unavailable Keystore defer collection to a later commit.
        }
    }

    companion object {
        private var restores = 0
        fun beginRestore() = synchronized(CredentialFields) { restores++ }
        fun endRestore() = synchronized(CredentialFields) { restores-- }
        private const val PREFIX = "vault:v1:"
        private val reference = Regex("vault:v1:[0-9a-f-]{36}")
        fun isReference(value: String) = reference.matches(value)
        // Only unit-test resources supply a provider. Never fall back after a device key error.
        private val defaultSource by lazy {
            ServiceLoader.load(CredentialKeySource::class.java, CredentialKeySource::class.java.classLoader)
                .firstOrNull() ?: DeviceKey("manga.translate.credentials.v1")
        }
    }
}
