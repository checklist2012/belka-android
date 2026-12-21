package space.djparkour.belka

import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal fun obj(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply {
    pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
private fun b64(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
private fun decode(value: String) = Base64.decode(value, Base64.DEFAULT)
private val rng = SecureRandom()
private fun bytes(count: Int) = ByteArray(count).also(rng::nextBytes)
private fun aad(vararg fields: Any): ByteArray =
    JSONArray(listOf("Belka v1", *fields)).toString().replace("\\/", "/").toByteArray()

private fun derive(password: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(password.toCharArray(), salt, 600_000, 256)
    return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
    finally { spec.clearPassword() }
}

private fun aes(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray, vararg fields: Any): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    cipher.updateAAD(aad(*fields))
    return cipher.doFinal(data)
}

private fun fixedCoordinate(value: BigInteger): ByteArray {
    val raw = value.toByteArray()
    return if (raw.size >= 32) raw.copyOfRange(raw.size - 32, raw.size)
    else ByteArray(32 - raw.size) + raw
}

internal object EncryptedBlob {
    fun newKey(): String {
        val key = bytes(32)
        return try { b64(key) } finally { key.fill(0) }
    }

    fun seal(kind: String, data: ByteArray, encodedKey: String = newKey()): Pair<String, ByteArray> {
        val key = decode(encodedKey)
        val nonce = bytes(12)
        return try {
            require(key.size == 32)
            encodedKey to (nonce + aes(Cipher.ENCRYPT_MODE, key, nonce, data, "blob-v1", kind))
        } finally { key.fill(0) }
    }

    fun open(kind: String, encodedKey: String, packet: ByteArray): ByteArray {
        val key = decode(encodedKey)
        return try {
            require(key.size == 32 && packet.size >= 28)
            aes(Cipher.DECRYPT_MODE, key, packet.copyOfRange(0, 12),
                packet.copyOfRange(12, packet.size), "blob-v1", kind)
        } finally { key.fill(0) }
    }
}

internal class Identity(
    val id: Long, val username: String, private val publicKey: String,
    private val secret: PrivateKey, private val pins: SharedPreferences,
) {
    private val pairs = ConcurrentHashMap<String, ByteArray>()

    fun persist(): JSONObject {
        val key = secret.encoded
        return try { obj("id" to id, "username" to username, "public" to publicKey, "key" to b64(key)) }
        finally { key.fill(0) }
    }

    fun pair(peer: JSONObject): ByteArray {
        val remote = peer.getLong("user_id")
        val name = peer.getString("username")
        val encoded = peer.getString("crypto_public_key")
        require(remote != id || (username == name && publicKey == encoded)) { L10n.t(R.string.belka_str_016) }
        val pin = JSONArray(listOf(username, name)).toString()
        val known = JSONArray(listOf(remote, encoded)).toString()
        val fingerprint = "$pin:$known"
        pairs[fingerprint]?.let { return it }
        synchronized(pins) {
            require(pins.getString(pin, null).let { it == null || it == known }) {
                L10n.t(R.string.belka_fmt_039, name)
            }
            val raw = decode(encoded)
            require(raw.size == 65 && raw[0].toInt() == 4) { L10n.t(R.string.belka_str_017) }
            val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
            val other = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve))
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(secret)
                doPhase(other, true)
                generateSecret()
            }
            val hmac = Mac.getInstance("HmacSHA256")
            hmac.init(SecretKeySpec(aad("pair"), "HmacSHA256"))
            val prk = hmac.doFinal(shared)
            shared.fill(0)
            hmac.init(SecretKeySpec(prk, "HmacSHA256"))
            prk.fill(0)
            val key = hmac.doFinal(aad(minOf(id, remote), maxOf(id, remote)) + byteArrayOf(1))
            pins.edit().putString(pin, known).apply()
            pairs[fingerprint] = key
            return key
        }
    }

    fun encrypt(room: Long, text: String, members: JSONArray): JSONObject {
        val key = bytes(32)
        val iv = bytes(12)
        val nonce = b64(iv)
        try {
            val envelopes = JSONArray()
            for (peer in members.objects()) {
                val member = peer.getLong("user_id")
                val wrapIv = bytes(12)
                envelopes.put(obj("user_id" to member, "iv" to b64(wrapIv), "wrapped_key" to
                    b64(aes(Cipher.ENCRYPT_MODE, pair(peer), wrapIv, key, "envelope", room, id, nonce, member))))
            }
            return obj("version" to 1, "iv" to nonce, "envelopes" to envelopes,
                "ciphertext" to b64(aes(Cipher.ENCRYPT_MODE, key, iv, text.toByteArray(), "message", room, id, nonce)))
        } finally { key.fill(0) }
    }

    fun decrypt(message: JSONObject): String {
        val payload = message.getJSONObject("payload")
        require(payload.getInt("version") == 1)
        val envelope = payload.getJSONArray("envelopes").objects().find { it.getLong("user_id") == id }
            ?: return L10n.t(R.string.belka_str_018)
        val room = message.getLong("conversation_id")
        val sender = message.getLong("user_id")
        val iv = payload.getString("iv")
        val key = aes(Cipher.DECRYPT_MODE, pair(message), decode(envelope.getString("iv")),
            decode(envelope.getString("wrapped_key")), "envelope", room, sender, iv, id)
        return try {
            aes(Cipher.DECRYPT_MODE, key, decode(iv), decode(payload.getString("ciphertext")),
                "message", room, sender, iv).decodeToString(throwOnInvalidSequence = true)
        } finally { key.fill(0) }
    }

    fun encodeMedia(key: ByteArray, room: Long, target: Long, kind: Int, pcm: ByteArray): ByteArray {
        val nonce = bytes(12)
        val body = aes(Cipher.ENCRYPT_MODE, key, nonce, pcm, "call-media", room, id, target, kind)
        return java.nio.ByteBuffer.allocate(21 + body.size).putLong(target).put(kind.toByte()).put(nonce).put(body).array()
    }

    fun decodeMedia(key: ByteArray, room: Long, source: Long, kind: Int, packet: ByteArray): ByteArray =
        aes(Cipher.DECRYPT_MODE, key, packet.copyOfRange(9, 21), packet.copyOfRange(21, packet.size),
            "call-media", room, source, id, kind)

    companion object {
        private val curve: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
        fun loginSecret(username: String, password: String): String =
            b64(derive(password, aad("login", username)))

        fun restore(saved: JSONObject, pins: SharedPreferences): Identity {
            val encoded = decode(saved.getString("key"))
            val key = try { KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(encoded)) }
            finally { encoded.fill(0) }
            return Identity(saved.getLong("id"), saved.getString("username"), saved.getString("public"), key, pins)
        }

        fun credentials(name: String, password: String, register: Boolean): JSONObject {
            val account = obj("username" to name, "login_secret" to b64(derive(password, aad("login", name))))
            if (!register) return account
            val pair = KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
            val point = (pair.public as ECPublicKey).w
            val public = b64(byteArrayOf(4) + fixedCoordinate(point.affineX) + fixedCoordinate(point.affineY))
            val salt = b64(bytes(16))
            val iv = bytes(12)
            val key = derive(password, aad("storage", name, salt))
            val encoded = pair.private.encoded
            try {
                account.put("crypto_public_key", public).put("key_salt", salt).put("key_iv", b64(iv))
                    .put("private_key_wrapped", b64(aes(Cipher.ENCRYPT_MODE, key, iv, encoded, "identity", name, public)))
            } finally { key.fill(0); encoded.fill(0) }
            return account
        }

        fun open(account: JSONObject, password: String, pins: SharedPreferences): Identity {
            val name = account.getString("username")
            val public = account.getString("crypto_public_key")
            val key = derive(password, aad("storage", name, account.getString("key_salt")))
            val pkcs8 = try {
                aes(Cipher.DECRYPT_MODE, key, decode(account.getString("key_iv")),
                    decode(account.getString("private_key_wrapped")), "identity", name, public)
            } finally { key.fill(0) }
            val secret = try { KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) }
            finally { pkcs8.fill(0) }
            return Identity(account.getLong("id"), name, public, secret, pins)
        }
    }
}
