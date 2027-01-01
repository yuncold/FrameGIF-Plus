// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only ciphertext is stored in preferences. Bind it to the exact protocol, host and port. */
internal object ProxySecrets {
    private const val ALIAS = "framegif.plus.download.proxy"
    private const val PROVIDER = "AndroidKeyStore"

    @Synchronized
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    fun encrypt(server: String, login: ProxyLogin): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(server.toByteArray())
        check(cipher.iv.size == 12)
        val encoded = login.encoded(server.substringBefore(':')).toByteArray()
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(encoded))
    }

    fun decrypt(server: String, encrypted: String): String {
        val bytes = Base64.getDecoder().decode(encrypted)
        require(bytes.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(server.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
}
