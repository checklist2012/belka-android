package space.djparkour.belka

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Короткий ключ инстанса по его URL: сессии разных серверов одной сети не смешиваются. */
internal fun instanceKey(baseUrl: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(baseUrl.trimEnd('/').toByteArray())
    return digest.joinToString("") { "%02x".format(it) }.take(8)
}

/**
 * Encrypts the current account and its session cookie with Android Keystore.
 * Дефолтный инстанс сети хранится под историческими именами (совместимость
 * с уже сохранёнными сессиями), остальные — со суффиксом instanceKey(baseUrl):
 * у каждого инстанса своя база, сессия одного не должна подставляться в другой.
 */
internal class SavedSession(context: Context, network: Network, baseUrl: String = network.url) {
    private val suffix = if (baseUrl.trimEnd('/') == network.url.trimEnd('/')) "" else "-${instanceKey(baseUrl)}"
    private val alias = "Belka.Session.${network.name}$suffix"
    private val file = AtomicFile(File(context.noBackupFilesDir, "session-${network.name.lowercase()}$suffix"))
    private val aad = baseUrl.trimEnd('/').toByteArray()
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun read(): JSONObject? {
        val saved = runCatching { file.readFully() }.getOrNull() ?: return null
        val key = keyStore().getKey(alias, null) as? SecretKey ?: return null
        if (saved.size < 29) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, saved.copyOfRange(0, 12)))
        cipher.updateAAD(aad)
        val decoded = cipher.doFinal(saved, 12, saved.size - 12)
        return try { JSONObject(decoded.decodeToString()) } finally { decoded.fill(0) }
    }

    fun write(data: JSONObject) {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        cipher.updateAAD(aad)
        val plaintext = data.toString().toByteArray()
        val encrypted = try { cipher.doFinal(plaintext) } finally { plaintext.fill(0) }
        val output = file.startWrite()
        try {
            output.write(cipher.iv)
            output.write(encrypted)
            file.finishWrite(output)
        } catch (e: Exception) { file.failWrite(output); throw e }
    }

    fun clear() { file.delete() }
}
