package space.djparkour.belka

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okio.ForwardingSink
import okio.buffer
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Отправка файлов через внешние файлообменники без регистрации.
 *
 * Провайдеры пингуются параллельно, самый быстрый доступный пробуем
 * первым: в России и на разных сетях доступность у всех разная, а жёстко
 * зашитый один сервис ломал бы отправку целиком при его блокировке.
 * Если первый отвечает ошибкой на самой заливке — пробуем следующий.
 */
internal object FileShare {
    data class Uploaded(val url: String, val provider: String)

    data class Card(val url: String, val name: String, val sizeText: String, val previewable: Boolean)

    // Приоритет: GoFile первым (если отвечает), дальше фолбэки по скорости пробы.
    // tmpfiles/catbox/litterbox убраны: их доступность/политики нестабильны.

    /** Обёртка тела запроса с прогрессом заливки (колбэк — с потока записи). */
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

    private val client = OkHttpClient.Builder()
        // File hosts are public Internet services. Never inherit the Yggdrasil
        // SOCKS5/Yggstack proxy used by the Belka connection.
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private fun ping(url: String): Long? {
        val started = android.os.SystemClock.elapsedRealtime()
        return runCatching {
            val request = try {
                Request.Builder().url(url).head().build()
            } catch (_: Exception) {
                Request.Builder().url(url).get().build()
            }
            client.newCall(request).execute().use { reply ->
                // Любой HTTP-ответ означает «сайт доступен»: метод может
                // не поддерживаться (405), но заливка при этом работает.
                if (reply.code in 100..599) android.os.SystemClock.elapsedRealtime() - started else null
            }
        }.getOrNull()
    }

    /** Проверяет всех провайдеров параллельно и сортирует по скорости. */
    fun reachableProviders(): List<String> {
        val latencies = ConcurrentHashMap<String, Long>()
        val probes = listOf(
            "gofile" to "https://api.gofile.io/servers",
            "filebin" to "https://filebin.net/",
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 6_000
        val workers = probes.map { (name, url) ->
            thread(name = "belka-ping-$name") { ping(url)?.let { latencies[name] = it } }
        }
        workers.forEach { worker ->
            worker.join((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
        val byLatency = latencies.entries.sortedBy { it.value }.map { it.key }
        // Пинг — только подсказка: на someMobile операторов HEAD блокируется,
        // а сама заливка работает. Поэтому при отсутствии ответов всё равно
        // пробуем провайдеров по умолчанию, а не сдаёмся сразу.
        if (byLatency.isEmpty()) return listOf("gofile", "filebin")
        // GoFile — основной: если отвечает, пробуем его первым независимо от пинга.
        return if ("gofile" in byLatency) listOf("gofile") + byLatency.filter { it != "gofile" } else byLatency
    }

    fun upload(file: File, displayName: String, mime: String?, status: (String) -> Unit): Uploaded {
        val ordered = reachableProviders()
        if (ordered.isEmpty()) {
            throw IllegalStateException(L10n.t(R.string.belka_str_008))
        }
        var lastError: Exception? = null
        for (provider in ordered) {
            try {
                status(L10n.t(R.string.belka_fmt_035, provider))
                // Прогресс — только при смене процента (статусы показывает UI).
                var lastPct = -1
                val onProgress: (Float) -> Unit = { fraction ->
                    val pct = (fraction * 100).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        status(L10n.t(R.string.belka_fmt_036, provider, pct))
                    }
                }
                val url = when (provider) {
                    "gofile" -> uploadGofile(file, displayName, mime, onProgress)
                    "filebin" -> uploadFilebin(file, displayName, onProgress)
                    else -> continue
                }
                return Uploaded(url, provider)
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw IllegalStateException(lastError?.message ?: L10n.t(R.string.belka_str_009))
    }

    private fun textReply(request: Request): String {
        client.newCall(request).execute().use { reply ->
            val text = reply.body?.string().orEmpty()
            if (!reply.isSuccessful) throw IllegalStateException(text.ifBlank { L10n.t(R.string.belka_fmt_001, reply.code) })
            return text.trim()
        }
    }

    private fun uploadGofile(file: File, name: String, mime: String?, onProgress: (Float) -> Unit = {}): String {
        val servers = JSONObject(textReply(Request.Builder().url("https://api.gofile.io/servers").get().build()))
        val server = servers.optJSONObject("data")?.optJSONArray("servers")?.optJSONObject(0)
            ?.optString("name")?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException(L10n.t(R.string.belka_str_010))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", name, CountingBody(file.asRequestBody(mime?.toMediaTypeOrNull()), onProgress))
            .build()
        val reply = JSONObject(textReply(Request.Builder().url("https://$server.gofile.io/contents/uploadfile").post(body).build()))
        return reply.optJSONObject("data")?.optString("downloadPage")?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException(L10n.t(R.string.belka_str_011))
    }

    private fun uploadFilebin(file: File, name: String, onProgress: (Float) -> Unit = {}): String {
        val encoded = URLEncoder.encode(name, "UTF-8")
        val request = Request.Builder().url("https://filebin.net/$encoded")
            .put(CountingBody(file.asRequestBody("application/octet-stream".toMediaTypeOrNull()), onProgress))
            .build()
        val text = textReply(request)
        // Filebin отвечает JSON с готовой ссылкой; формат словаря может
        // отличаться — парсим либерально: любая https-ссылка из ответа годится.
        Regex("""https://[^\s\"']+""").find(text)?.value?.let { return it }
        return "https://filebin.net/$encoded"
    }

    private val knownHosts = listOf(
        "gofile.io", "filebin.net", "wormhole.app", "upload.disroot.org", "send.vis.ee",
    )

    private fun isKnownHost(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return knownHosts.any { host == it || host.endsWith(".$it") }
    }

    private val previewExt = listOf(
        "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "mp4", "webm", "mov", "mp3", "wav", "ogg",
        "opus", "pdf", "txt",
    )

    fun previewable(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        if (previewExt.any { path.endsWith(".$it") }) return true
        // Лендинг файлообменника сам умеет показывать превью.
        return isKnownHost(url)
    }

    /** Карточка файла из текста сообщения: наша строка «📎 Файл: …» или чужая ссылка на известный хост. */
    fun card(text: String): Card? {
        val url = Regex("""https?://[^\s<>]+""").find(text)?.value?.trimEnd('.', ',', ')') ?: return null
        val hostKnown = isKnownHost(url)
        val marker = text.lineSequence().firstOrNull { it.startsWith("📎") }
        if (marker == null && !hostKnown) return null
        // Префикс «File:/Файл:» локализован на отправителе, поэтому режем
        // только по эмодзи — карточка должна работать и для чужого языка UI.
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
