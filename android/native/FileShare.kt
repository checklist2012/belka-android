package space.djparkour.belka

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okio.buffer
import org.json.JSONObject
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Отправка файлов только через GoFile — публичный файлообменник без регистрации.
 *
 * Для загрузки используется отдельный клиент с Proxy.NO_PROXY: файлы идут
 * в обычный интернет мимо Yggdrasil/SOCKS5-прокси, которым пользуется сам
 * чат. Без этого на YGG-инстансе заливка уходила бы в сеть Ygg, где GoFile
 * недоступен, и прикрепление файла никогда не завершалось.
 *
 * Файл не шифруется сквозным шифрованием Belka и доступен по ссылке —
 * пользователь подтверждает это до выбора файла.
 */
internal object FileShare {
    data class Uploaded(val url: String, val provider: String)

    data class Card(val url: String, val name: String, val sizeText: String, val previewable: Boolean)

    private const val PROVIDER = "gofile"
    private const val API = "https://api.gofile.io/servers"

    /** Тело запроса, которое сообщает прогресс заливки в UI. */
    private class CountingBody(
        private val delegate: okhttp3.RequestBody,
        private val onProgress: (Float) -> Unit,
    ) : okhttp3.RequestBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun writeTo(sink: okio.BufferedSink) {
            val total = contentLength()
            val counting = object : okio.ForwardingSink(sink) {
                private var written = 0L
                override fun write(source: okio.Buffer, byteCount: Long) {
                    super.write(source, byteCount)
                    written += byteCount
                    if (total > 0) onProgress(written.toFloat() / total)
                }
            }
            val buffered = counting.buffer()
            delegate.writeTo(buffered)
            buffered.flush()
        }
    }

    // Публичный интернет, а не Ygg: важно сохранить Proxy.NO_PROXY.
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun textReply(request: Request): String {
        client.newCall(request).execute().use { reply ->
            val text = reply.body?.string().orEmpty()
            if (!reply.isSuccessful) {
                throw IllegalStateException(text.ifBlank { L10n.t(R.string.belka_fmt_001, reply.code) })
            }
            return text.trim()
        }
    }

    /** Быстрая проверка: GoFile доступен, если пришёл любой HTTP-ответ. */
    private fun gofileAvailable(): Boolean = runCatching {
        client.newCall(Request.Builder().url(API).head().build()).execute().use { reply ->
            reply.code in 100..599
        }
    }.getOrDefault(false)

    fun upload(file: File, displayName: String, mime: String?, status: (String) -> Unit): Uploaded {
        status(L10n.t(R.string.belka_fmt_035, PROVIDER))
        if (!gofileAvailable()) throw IllegalStateException(L10n.t(R.string.belka_str_008))

        // Прогресс показываем только при смене процента, чтобы не дёргать UI.
        var lastPct = -1
        val onProgress: (Float) -> Unit = { fraction ->
            val pct = (fraction * 100).toInt()
            if (pct != lastPct) {
                lastPct = pct
                status(L10n.t(R.string.belka_fmt_036, PROVIDER, pct))
            }
        }
        return Uploaded(uploadGofile(file, displayName, mime, onProgress), PROVIDER)
    }

    private fun uploadGofile(file: File, name: String, mime: String?, onProgress: (Float) -> Unit): String {
        val servers = JSONObject(textReply(Request.Builder().url(API).get().build()))
        val server = servers.optJSONObject("data")?.optJSONArray("servers")?.optJSONObject(0)
            ?.optString("name")?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,63}")) }
            ?: throw IllegalStateException(L10n.t(R.string.belka_str_010))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", name, CountingBody(file.asRequestBody(mime?.toMediaTypeOrNull()), onProgress))
            .build()
        val reply = JSONObject(textReply(Request.Builder().url("https://$server.gofile.io/contents/uploadfile").post(body).build()))
        return reply.optJSONObject("data")?.optString("downloadPage")?.takeIf {
            it.startsWith("https://") && isGofile(it) && java.net.URI(it).userInfo == null
        }
            ?: throw IllegalStateException(L10n.t(R.string.belka_str_011))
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

    fun messageText(displayName: String, size: Long, url: String): String {
        val sizeText = when {
            size >= 1024L * 1024 * 1024 -> L10n.t(R.string.belka_fmt_903, "%.1f".format(size / 1073741824.0))
            size >= 1024 * 1024 -> L10n.t(R.string.belka_fmt_904, "%.1f".format(size / 1048576.0))
            size >= 1024 -> L10n.t(R.string.belka_fmt_002, size / 1024)
            else -> L10n.t(R.string.belka_fmt_037, size)
        }
        return L10n.t(R.string.belka_fmt_038, displayName, sizeText, url)
    }
}
