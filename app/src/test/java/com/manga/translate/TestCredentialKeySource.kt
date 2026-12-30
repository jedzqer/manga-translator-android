package com.manga.translate

import com.manga.translate.settings.CredentialKeySource
import javax.crypto.KeyGenerator

/** Robolectric lacks AndroidKeyStore. Exercise the same AES-GCM code with a JVM-only key. */
internal class TestCredentialKeySource : CredentialKeySource {
    private val key = KeyGenerator.getInstance("AES").generateKey()
    override fun key(create: Boolean) = key
}
