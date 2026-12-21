package space.djparkour.belka

import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.InterruptedIOException

internal object FileShare {
    private const val CHUNK = 512 * 1024
    const val MAX_BYTES = 100L * 1024 * 1024

    data class Attachment(val id: Long, val name: String, val size: Long, val key: String) {
        fun marker() = obj("belka-file-v1" to id, "name" to name, "size" to size, "key" to key)
    }

    data class Card(
        val url: String, val name: String, val sizeText: String, val previewable: Boolean,
        val encrypted: Attachment? = null,
    )

    private fun safeName(name: String): String {
        return name.take(255).replace(Regex("""[\\/\p{Cntrl}]"""), "_").ifBlank { "file" }
    }

    fun cancel(api: Connection, id: Long) {
        runCatching { api.delete("/attachments/$id") }
    }

    fun upload(
        api: Connection, room: Long, file: File, displayName: String, current: () -> Boolean,
    ): Attachment {
        val size = file.length()
        require(size in 0L..MAX_BYTES)
        val key = EncryptedBlob.newKey()
        val response = api.post("/conversations/$room/attachments", obj("size" to size)) as JSONObject
        val id = response.getLong("id")
        require(id > 0)
        try {
            DataInputStream(file.inputStream()).use { input ->
                val count = ((size + CHUNK - 1) / CHUNK).coerceAtLeast(1).toInt()
                for (index in 0 until count) {
                    if (!current()) throw InterruptedIOException()
                    val bytes = ByteArray(minOf(CHUNK.toLong(), size - index.toLong() * CHUNK).toInt())
                    input.readFully(bytes)
                    val (_, packet) = EncryptedBlob.seal("attachment:$index", bytes, key)
                    api.putBytes("/attachments/$id/$index", packet)
                }
            }
            return Attachment(id, safeName(displayName), size, key)
        } catch (error: Exception) {
            cancel(api, id)
            throw error
        }
    }

    fun download(api: Connection, info: Attachment, file: File, current: () -> Boolean) {
        file.outputStream().use { output ->
            val count = ((info.size + CHUNK - 1) / CHUNK).coerceAtLeast(1).toInt()
            for (index in 0 until count) {
                if (!current()) throw InterruptedIOException()
                val length = minOf(CHUNK.toLong(), info.size - index.toLong() * CHUNK).toInt()
                val packet = api.getBytes("/attachments/${info.id}/$index", length + 28)
                require(packet.size == length + 28)
                output.write(EncryptedBlob.open("attachment:$index", info.key, packet))
            }
        }
    }

    private fun isGofile(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == "gofile.io" || host.endsWith(".gofile.io")
    }

    private val previewExt = listOf(
        "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "mp4", "webm", "mov", "mp3", "wav", "ogg",
        "opus", "pdf", "txt",
    )

    fun previewable(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return previewExt.any { path.endsWith(".$it") } || isGofile(url)
    }

    /** Карточка файла: наша строка «📎 Файл: …» либо ссылка на GoFile. */
    fun card(text: String): Card? {
        if (text.trimStart().startsWith('{')) {
            runCatching {
                val value = JSONObject(text)
                val id = value.getLong("belka-file-v1")
                val size = value.getLong("size")
                require(id > 0 && size in 0L..MAX_BYTES)
                val info = Attachment(id, safeName(value.getString("name")), size, value.getString("key"))
                return Card("", info.name, sizeText(size), false, info)
            }
        }
        val url = Regex("""https?://[^\s<>]+""").find(text)?.value?.trimEnd('.', ',', ')') ?: return null
        val marker = text.lineSequence().firstOrNull { it.startsWith("📎") }
        if (marker == null && !isGofile(url)) return null
        // Префикс локализован на отправителе, поэтому режем только по эмодзи.
        val name = marker?.removePrefix("📎")?.trim()?.substringBeforeLast(" (")?.trim()
            ?.takeIf(String::isNotBlank)
            ?: url.substringAfterLast('/').substringBefore('?').ifBlank { L10n.t(R.string.belka_str_013) }
        val sizeText = marker?.substringAfter("(", "")?.substringBefore(")")?.takeIf(String::isNotBlank).orEmpty()
        return Card(url, name, sizeText, previewable(url))
    }

    private fun sizeText(size: Long): String =
        when {
            size >= 1024L * 1024 * 1024 -> L10n.t(R.string.belka_fmt_903, "%.1f".format(size / 1073741824.0))
            size >= 1024 * 1024 -> L10n.t(R.string.belka_fmt_904, "%.1f".format(size / 1048576.0))
            size >= 1024 -> L10n.t(R.string.belka_fmt_002, size / 1024)
            else -> L10n.t(R.string.belka_fmt_037, size)
        }
}
