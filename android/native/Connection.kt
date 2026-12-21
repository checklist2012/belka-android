package space.djparkour.belka

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.AtomicFile
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import yggsocks.Yggsocks

internal enum class Network(val label: String, val url: String, val limit: Int) {
    CLEAR("Clearnet", ServerConfig.CLEAR_URL, 5000),
    YGG("Yggdrasil", ServerConfig.YGG_URL, 500);
}

internal class RequestFailure(val status: Int, message: String) : Exception(message)

private class SessionCookies : CookieJar {
    private var values: List<Cookie> = emptyList()
    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        values = (values.filterNot { old -> cookies.any { it.name == old.name } } + cookies)
            .filter { it.expiresAt > System.currentTimeMillis() }
    }
    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
        values.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
    @Synchronized fun replace(cookies: List<Cookie>) { values = cookies }
}

internal class Connection private constructor(
    val network: Network,
    @Volatile private var node: yggsocks.Proxy?,
    @Volatile private var client: OkHttpClient,
    private val cookies: SessionCookies,
    private val yggFactory: ((Int) -> yggsocks.Proxy)? = null,
    val yggLogPath: String = "",
    val baseUrl: String = network.url,
) : Closeable {
    @Volatile var lastProbeError: String? = null
        private set
    // Ygg-нода уже сошлась хотя бы раз: транспорт можно переиспользовать
    // для другого инстанса той же сети, не пересоздавая ноду.
    @Volatile var yggConverged = false
    fun get(path: String): Any = request(path, null)
    fun post(path: String, data: JSONObject = JSONObject()): Any = request(path, data)
    fun delete(path: String): Any = request(path, null, delete = true)
    fun delete(path: String, data: JSONObject): Any = request(path, data, delete = true)
    fun probe(): Boolean {
        return try {
            val call = client.newCall(Request.Builder().url(baseUrl + "/stats").build())
            // Первый маршрут через Yggdrasil на слабом телефоне/сети может
            // строиться дольше быстрых 4 секунд: даём proxied-запросу время
            // (25 c > Go-дозвона SOCKS в 20 c, чтобы не срывать route discovery).
            call.timeout().timeout(if (network == Network.YGG) 25 else 4, TimeUnit.SECONDS)
            call.execute().use { reply ->
                if (!reply.isSuccessful) {
                    lastProbeError = "HTTP ${reply.code}"
                    return@use false
                }
                val ok = JSONObject(reply.body?.string().orEmpty()).has("users")
                lastProbeError = if (ok) null else L10n.t(R.string.belka_str_006)
                ok
            }
        } catch (error: Exception) {
            lastProbeError = "${error.javaClass.simpleName}: ${error.message}"
            false
        }
    }
    private fun request(path: String, data: JSONObject?, delete: Boolean = false): Any {
        require(path.startsWith('/') && !path.startsWith("//"))
        // Идемпотентные GET повторяем один раз после обрыва сети/маршрута:
        // на мобильной сети соединение часто умирает ровно в момент запроса.
        val attempts = if (data == null && !delete) 2 else 1
        var lastError: Exception? = null
        for (attempt in 1..attempts) {
            try {
                val builder = Request.Builder().url(baseUrl + path)
                if (delete) builder.delete()
                else if (data != null) builder.post(data.toString().toRequestBody("application/json".toMediaType()))
                val call = client.newCall(builder.build())
                call.timeout().timeout(if (network == Network.YGG) 25_000 else 12_000, java.util.concurrent.TimeUnit.MILLISECONDS)
                return call.execute().use { reply ->
                    val text = reply.body?.string().orEmpty()
                    if (!reply.isSuccessful) throw RequestFailure(reply.code, text.ifBlank { L10n.t(R.string.belka_fmt_001, reply.code) })
                    if (text.isBlank()) JSONObject.NULL else JSONTokener(text).nextValue()
                }
            } catch (error: IOException) {
                lastError = error
                if (attempt < attempts) Thread.sleep(700)
            }
        }
        throw lastError ?: IOException("request failed")
    }

    /// Загрузка голосового сообщения (бинарь) на сервер; возвращает его id.
    fun uploadVoice(bytes: ByteArray, conversationId: Long, durationSecs: Int, mime: String): Long {
        val request = Request.Builder()
            .url(baseUrl + "/voice-messages")
            .header("X-Conversation-Id", conversationId.toString())
            .header("X-Duration-Secs", durationSecs.toString())
            .post(bytes.toRequestBody(mime.toMediaType()))
            .build()
        return client.newCall(request).execute().use { reply ->
            val text = reply.body?.string().orEmpty()
            if (!reply.isSuccessful) throw RequestFailure(reply.code, text.ifBlank { L10n.t(R.string.belka_fmt_001, reply.code) })
            JSONObject(text).getLong("id")
        }
    }

    /// Сырые байты по пути (скачивание голосового; сервер удаляет после прослушивания всеми).
    fun getBytes(path: String): ByteArray {
        return client.newCall(Request.Builder().url(baseUrl + path).build()).execute().use { reply ->
            if (!reply.isSuccessful) throw RequestFailure(reply.code, L10n.t(R.string.belka_str_007))
            reply.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * Скачивание файла (APK обновления) в dest потоково, с прогрессом.
     * Возвращает false при отмене через isCancelled; progress зовётся с потока загрузки.
     */
    fun downloadFile(path: String, dest: java.io.File, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit): Boolean {
        val request = Request.Builder().url(baseUrl + path).build()
        return client.newCall(request).execute().use { reply ->
            if (!reply.isSuccessful) throw RequestFailure(reply.code, L10n.t(R.string.belka_fmt_001, reply.code))
            val body = reply.body ?: return false
            val total = body.contentLength()
            body.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (isCancelled()) return false
                        done += read
                        out.write(buffer, 0, read)
                        onProgress(done, total)
                    }
                }
            }
            true
        }
    }

    fun socket(path: String, listener: WebSocketListener): WebSocket =
        client.newWebSocket(Request.Builder().url(baseUrl + path).build(), listener)

    // Перезапуск Ygg-ноды с ротацией пиров: сеть могла быть не готова в
    // момент старта (DNS/маршрут), а свежая нода перечитывает DNS и
    // заново набирает пиров с другого конца списка.
    @Synchronized fun restartYgg(attempt: Int): Boolean {
        val factory = yggFactory ?: return false
        // Сначала поднимаем новую ноду (пробуем соседние ротации), и только
        // потом гасим старую: раньше stop() шёл первым, и на время старта
        // SOCKS-порт был мёртв — звонок в этот момент обрывался гарантированно.
        // При неудаче всех ротаций старая нода остаётся жить.
        var next: yggsocks.Proxy? = null
        for (a in attempt until attempt + 3) {
            next = runCatching { factory(a) }.getOrNull()
            if (next != null) break
        }
        val fresh = next ?: return false
        val old = node
        node = fresh
        client = buildClient(fresh, cookies)
        runCatching { old?.stop() }
        return true
    }

    /**
     * Новый Connection на другой адрес ТОГО ЖЕ транспорта: та же Ygg-нода
     * и cookie-jar, новый OkHttp-клиент. Старый клиент гасится без остановки
     * ноды — смена инстанса внутри сети сеть не переподключает.
     */
    fun retarget(newBaseUrl: String): Connection {
        val fresh = Connection(
            network, node, buildClient(node, cookies), cookies,
            yggFactory, yggLogPath, newBaseUrl,
        )
        fresh.yggConverged = yggConverged
        fresh.lastProbeError = lastProbeError
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        return fresh
    }

    fun cookiesForStorage(): JSONArray = JSONArray(cookies.loadForRequest(baseUrl.toHttpUrl()).map(Cookie::toString))
    fun restoreCookies(data: JSONArray) {
        val origin = baseUrl.toHttpUrl()
        cookies.replace((0 until data.length()).mapNotNull { Cookie.parse(origin, data.getString(it)) })
    }
    fun clearCookies() { cookies.replace(emptyList()) }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        node?.stop()
    }

    companion object {
        // Default Yggdrasil router uses a private CA, so its exact router
        // certificate is pinned (same DER as desktop assets/router_certificate.pem).
        // Every other host/certificate still goes through the system WebPKI
        // trust store and OkHttp hostname verification.
        @Volatile private var pinnedRouterDer: ByteArray? = null

        private class PinnedRouterTrustManager(
            private val system: X509TrustManager,
            private val pinned: ByteArray?,
        ) : X509TrustManager {
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                if (leaf != null && pinned != null && leaf.encoded.contentEquals(pinned)) {
                    leaf.checkValidity()
                    return
                }
                system.checkServerTrusted(chain, authType)
            }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                system.checkClientTrusted(chain, authType)
            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }

        private fun systemTrustManager(): X509TrustManager {
            val factory = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm(),
            )
            factory.init(null as java.security.KeyStore?)
            return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
        }

        private fun buildClient(proxy: yggsocks.Proxy?, cookies: SessionCookies): OkHttpClient {
            val actual = if (proxy == null) Proxy.NO_PROXY
            else Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", proxy.port().toInt()))
            return OkHttpClient.Builder().proxy(actual).cookieJar(cookies).followRedirects(false)
                .connectTimeout(5, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .let { builder ->
                    if (proxy == null) {
                        builder
                    } else {
                        val tm = PinnedRouterTrustManager(systemTrustManager(), pinnedRouterDer)
                        val sc = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), null) }
                        builder.sslSocketFactory(sc.socketFactory, tm)
                    }
                }
                .build()
        }

        /**
         * Куда писать лог Ygg-ноды, чтобы его можно было достать с телефона:
         * сначала пробуем прямые Downloads, потом MediaStore (API 29+),
         * в крайнем случае — прежняя папка приложения.
         *
         * Лог НИКОГДА не удаляем: при переполнении он переименовывается в
         * belka-ygg.log.1 и лежит рядом — пользователь забирает оба файла.
         */
        private fun rotateOversized(f: File) {
            if (!f.exists() || f.length() <= 4 * 1024 * 1024) return
            val prev = File(f.parentFile, f.name + ".1")
            runCatching {
                if (prev.exists()) prev.delete()
                f.renameTo(prev)
            }
        }

        private fun yggLogPath(context: Context): String {
            val fallback = File(context.getExternalFilesDir(null) ?: context.cacheDir, "ygg.log")
            // 1) Прямой путь в публичные Downloads (часть OEM/старых API пускает).
            try {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (dir != null && (dir.exists() || dir.mkdirs())) {
                    val f = File(dir, "belka-ygg.log")
                    f.appendText("") // пробная запись: Go-нода откроет файл сама
                    rotateOversized(f)
                    return f.absolutePath
                }
            } catch (_: Exception) {
            }
            // 2) MediaStore: файл виден в Downloads любому файловому менеджеру.
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    val resolver = context.contentResolver
                    var existingPath: String? = null
                    var existingUri: android.net.Uri? = null
                    var existingSize = 0L
                    resolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(
                            MediaStore.MediaColumns._ID,
                            MediaStore.MediaColumns.DATA,
                            MediaStore.MediaColumns.SIZE,
                        ),
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                        arrayOf("belka-ygg.log"),
                        null,
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
                            val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                            val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                            if (idIdx >= 0) {
                                existingUri = android.content.ContentUris.withAppendedId(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(idIdx),
                                )
                            }
                            if (dataIdx >= 0) existingPath = c.getString(dataIdx)
                            if (sizeIdx >= 0) existingSize = c.getLong(sizeIdx)
                        }
                    }
                    if (existingUri != null && existingSize > 4 * 1024 * 1024) {
                        // Ротация без удаления: переименовываем в belka-ygg.log.1.
                        try {
                            resolver.query(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                arrayOf(MediaStore.MediaColumns._ID),
                                "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                                arrayOf("belka-ygg.log.1"),
                                null,
                            )?.use { c ->
                                if (c.moveToFirst()) {
                                    val i = c.getColumnIndex(MediaStore.MediaColumns._ID)
                                    if (i >= 0) {
                                        resolver.delete(
                                            android.content.ContentUris.withAppendedId(
                                                MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(i),
                                            ),
                                            null, null,
                                        )
                                    }
                                }
                            }
                            val rename = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, "belka-ygg.log.1")
                            }
                            if (resolver.update(existingUri!!, rename, null, null) > 0) {
                                existingUri = null
                                existingPath = null
                            }
                            // Не вышло переименовать — оставляем файл как есть и дописываем дальше.
                        } catch (_: Exception) {
                        }
                    }
                    if (existingPath != null) {
                        // Go-нода откроет файл по прямому пути — проверяем, что путь рабочий.
                        val writable = runCatching { File(existingPath!!).appendText(""); true }.getOrDefault(false)
                        if (writable) return existingPath!!
                    } else {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, "belka-ygg.log")
                            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            var path: String? = null
                            runCatching {
                                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                                    if (c.moveToFirst()) {
                                        val i = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                                        if (i >= 0) path = c.getString(i)
                                    }
                                }
                            }
                            val resolved = path
                                ?: "/storage/emulated/0/${Environment.DIRECTORY_DOWNLOADS}/belka-ygg.log"
                            val writable = runCatching { File(resolved).appendText(""); true }.getOrDefault(false)
                            if (writable) return resolved
                            // Свой пустой файл в Downloads не оставляем, лог уйдёт в фолбэк ниже.
                            runCatching { resolver.delete(uri, null, null) }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            rotateOversized(fallback)
            return fallback.absolutePath
        }

        fun start(context: Context, network: Network, baseUrl: String = network.url): Connection {
            if (pinnedRouterDer == null) {
                runCatching {
                    context.resources.openRawResource(R.raw.router_certificate).use { pinnedRouterDer = it.readBytes() }
                }
            }
            val cookies = SessionCookies()
            if (network != Network.YGG) {
                return Connection(network, null, buildClient(null, cookies), cookies, baseUrl = baseUrl)
            }
            val identity = AtomicFile(File(context.noBackupFilesDir, "ygg-node.json"))
            val saved = try { identity.readFully() } catch (_: FileNotFoundException) {
                val generated = Yggsocks.generateIdentity()
                val file = identity.startWrite()
                try { file.write(generated); identity.finishWrite(file) }
                catch (e: Exception) { identity.failWrite(file); throw e }
                generated
            }
            val rawPeers = context.assets.open("ygg-peers.json").bufferedReader().use { text ->
                val array = JSONArray(text.readText())
                (0 until array.length()).map { array.getString(it) }
            }
            // Только TLS с камуфляжем sni=vk.ru: QUIC на части устройств/версий
            // Android (старый quic-go стек) ломает старт ноды, а plain TCP
            // без маски виден DPI. Если в ассете вдруг не осталось TLS —
            // падаем обратно на полный список, лишь бы нода стартовала.
            val tlsPeers = rawPeers.filter { it.startsWith("tls://") }.map { peer ->
                val base = peer.substringBefore('?')
                val params = peer.substringAfter('?', "")
                    .split('&')
                    .filter { it.isNotEmpty() && !it.startsWith("sni=") }
                base + "?" + (params + "sni=vk.ru").joinToString("&")
            }
            // Резолвим хосты сами системным InetAddress: у Go-резолвера на части
            // Android/EMUI нет доступа к системному DNS, и часть пиров просто
            // не дозванивается (в логе ноды видны только первые подключившиеся).
            // SNI при этом остаётся vk.ru, имя хоста для TLS не используется.
            // Резолв пиров — параллельно: последовательно 73 DNS-запроса на слабом
            // DNS давали секунды лишней задержки старта ноды.
            val dnsPool = java.util.concurrent.Executors.newFixedThreadPool(16)
            val resolvedPeers = try {
                tlsPeers.ifEmpty { rawPeers }.map { peer ->
                    val future = dnsPool.submit(java.util.concurrent.Callable {
                        runCatching {
                            val uri = java.net.URI(peer)
                            val host = uri.host ?: return@runCatching peer
                            val addr = java.net.InetAddress.getAllByName(host)
                                .firstOrNull { it is java.net.Inet4Address }
                                ?: return@runCatching peer
                            "tls://" + addr.hostAddress + peer.substringAfter("://").substringAfter(host)
                        }.getOrDefault(peer)
                    })
                    peer to future
                }.map { (peer, future) ->
                    runCatching { future.get(3, TimeUnit.SECONDS) }
                        .getOrElse { future.cancel(true); peer }
                }
            } finally {
                dnsPool.shutdownNow()
            }
            val peerList = resolvedPeers
            val url = java.net.URI(baseUrl)
            val host = url.host.removeSurrounding("[", "]")
            val port = url.port.toLong()
            val privateKey = JSONObject(saved.decodeToString()).getString("PrivateKey")
            // Лог ноды — временно в Downloads: папку Android/data/... на части
            // телефонов (Honor/EMUI) нельзя ни прочитать, ни скопировать
            // файловым менеджером, а лог нужен именно для диагностики отказа Ygg.
            val logPath = yggLogPath(context)
            var currentKey = privateKey
            val factory: (Int) -> yggsocks.Proxy = { attempt ->
                // После пары неудачных рестартов пробуем свежую идентичность:
                // адрес ноды выводится из ключа, и если старый адрес коллидирует
                // с другой нодой (или ключ в бане у пиров), маршруты к нам не
                // сходятся никогда. Новый ключ = новый адрес, для mesh безвредно.
                if (attempt >= 2) {
                    runCatching {
                        val generated = Yggsocks.generateIdentity()
                        val file = identity.startWrite()
                        try { file.write(generated); identity.finishWrite(file) }
                        catch (e: Exception) { identity.failWrite(file); throw e }
                        currentKey = JSONObject(generated.decodeToString()).getString("PrivateKey")
                    }
                }
                val drop = if (peerList.isEmpty()) 0 else (attempt * 4) % peerList.size
                val peers = JSONArray(peerList.drop(drop) + peerList.take(drop))
                val settings = obj(
                    "PrivateKey" to currentKey,
                    "Peers" to peers, "InterfacePeers" to JSONObject(), "Listen" to JSONArray(),
                    "MulticastInterfaces" to JSONArray(), "AllowedPublicKeys" to JSONArray(),
                    "GroupPassword" to "", "IfName" to "none", "IfMTU" to 65535,
                    "NodeInfoPrivacy" to true, "NodeInfo" to JSONObject(),
                )
                Yggsocks.startWithLog(settings.toString().toByteArray(), host, port, logPath)
            }
            // Старт ноды может падать на части устройств/версий Android
            // (старый quic-go стек, DNS, гонка с сетью): пробуем несколько
            // ротаций списка пиров, прежде чем сдаться вызывающему коду.
            var ygg: yggsocks.Proxy? = null
            var lastError: Exception? = null
            for (attempt in 0..8) {
                try {
                    ygg = factory(attempt)
                    break
                } catch (error: Exception) {
                    lastError = error
                }
            }
            val node = ygg ?: throw (lastError ?: IOException("Ygg node failed to start"))
            return Connection(network, node, buildClient(node, cookies), cookies, factory, logPath, baseUrl)
        }
    }
}
