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
    private val yggFactory: ((Int, Boolean) -> yggsocks.Proxy)? = null,
    val yggLogPath: String = "",
    val baseUrl: String = network.url,
    private val saveRoute: (() -> Unit)? = null,
) : Closeable {
    @Volatile private var closed = false
    private val recovering = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastRecoveryAt = 0L
    @Volatile private var recoveryCandidate: Connection? = null
    @Volatile var lastProbeError: String? = null
        private set
    // Ygg-нода уже сошлась хотя бы раз: транспорт можно переиспользовать
    // для другого инстанса той же сети, не пересоздавая ноду.
    @Volatile var yggConverged = false
    fun get(path: String): Any = request(path, null)
    fun post(path: String, data: JSONObject = JSONObject()): Any {
        val message = path.startsWith("/conversations/") && path.endsWith("/messages")
        val body = if (message && !data.has("request_id")) JSONObject(data.toString())
            .put("request_id", java.util.UUID.randomUUID().toString()) else data
        return request(path, body)
    }
    fun delete(path: String): Any = request(path, null, delete = true)
    fun delete(path: String, data: JSONObject): Any = request(path, data, delete = true)
    fun probe(): Boolean {
        if (closed || Thread.currentThread().isInterrupted) return false
        return try {
            fun fetch(path: String): Pair<Int, String> {
                val call = client.newCall(Request.Builder().url(baseUrl + path).build())
                call.timeout().timeout(if (network == Network.YGG) 25 else 4, TimeUnit.SECONDS)
                return call.execute().use { reply -> reply.code to reply.body?.string().orEmpty() }
            }
            val (code, body) = fetch("/health").let { if (it.first == 404) fetch("/stats") else it }
            if (code !in 200..299) {
                lastProbeError = "HTTP $code"
                false
            } else {
                val value = JSONObject(body)
                val ok = value.optBoolean("belka") || value.has("users")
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
        val idempotentMessage = !delete && path.startsWith("/conversations/") &&
            path.endsWith("/messages") && data?.has("request_id") == true
        val attempts = if ((data == null && !delete) || idempotentMessage) 2 else 1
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
            } catch (error: RequestFailure) {
                if (!idempotentMessage || error.status !in listOf(502,503,504) || attempt == attempts) throw error
                lastError = error
                Thread.sleep(700)
            } catch (error: IOException) {
                if (closed || Thread.currentThread().isInterrupted) throw error
                lastError = error
                if (attempt < attempts) Thread.sleep(700)
            }
        }
        throw lastError ?: IOException("request failed")
    }

    /// Загрузка голосового сообщения (бинарь) на сервер; возвращает его id.
    fun uploadVoice(bytes: ByteArray, conversationId: Long, durationSecs: Int): Long {
        val request = Request.Builder()
            .url(baseUrl + "/voice-messages")
            .header("X-Conversation-Id", conversationId.toString())
            .header("X-Duration-Secs", durationSecs.toString())
            .post(bytes.toRequestBody("application/vnd.belka.encrypted".toMediaType()))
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
    fun restartYgg(attempt: Int): Boolean {
        val factory = yggFactory ?: return false
        if (Thread.currentThread().isInterrupted || closed || !recovering.compareAndSet(false, true)) return false
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (yggConverged && lastRecoveryAt != 0L && now - lastRecoveryAt < 45_000) return false
            lastRecoveryAt = now
            val fresh = runCatching { factory(attempt, true) }.getOrNull() ?: return false
            val trial = try {
                Connection(network, fresh, buildClient(fresh, cookies), cookies, baseUrl = baseUrl)
            } catch (_: Exception) {
                fresh.stop()
                return false
            }
            recoveryCandidate = trial
            if (closed || Thread.currentThread().isInterrupted || !trial.probe()) {
                lastProbeError = trial.lastProbeError
                trial.close()
                return false
            }
            synchronized(this) {
                if (closed) {
                    trial.close()
                    return false
                }
                recoveryCandidate = null
                val old = node
                val oldClient = client
                node = fresh
                client = trial.client
                markYggReady()
                lastProbeError = null
                oldClient.dispatcher.cancelAll()
                oldClient.connectionPool.evictAll()
                runCatching { old?.stop() }
            }
            return true
        } finally {
            recoveryCandidate = null
            recovering.set(false)
        }
    }

    /**
     * Новый Connection на другой адрес ТОГО ЖЕ транспорта: та же Ygg-нода
     * и cookie-jar, новый OkHttp-клиент. Старый клиент гасится без остановки
     * ноды — смена инстанса внутри сети сеть не переподключает.
     */
    fun markYggReady() { if (network == Network.YGG) { yggConverged = true; saveRoute?.invoke() } }

    fun retarget(newBaseUrl: String): Connection {
        val fresh = Connection(
            network, node, buildClient(node, cookies), cookies,
            yggFactory, yggLogPath, newBaseUrl, saveRoute,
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

    fun cancelRequests() {
        client.dispatcher.cancelAll()
        recoveryCandidate?.client?.dispatcher?.cancelAll()
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        recoveryCandidate?.close()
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

        // Android's X509TrustManagerExtensions discovers the hostname-aware
        // overload reflectively when a domain-specific network security config
        // is active. Keep this class/method public at the JVM level: a private
        // wrapper exposing only the legacy 2-argument method fails the TLS
        // handshake before OkHttp can apply hostname verification.
        internal class PinnedRouterTrustManager(
            private val system: X509TrustManager,
            private val pinned: ByteArray?,
        ) : X509TrustManager {
            private val systemExtensions = android.net.http.X509TrustManagerExtensions(system)

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                if (leaf != null && pinned != null && leaf.encoded.contentEquals(pinned)) {
                    leaf.checkValidity()
                    return
                }
                system.checkServerTrusted(chain, authType)
            }

            /**
             * Required by Android for domain-specific Network Security Config.
             * Delegate the non-pinned case to the platform extension so its
             * trust anchors and policy are selected for the actual host.
             */
            @Suppress("unused")
            fun checkServerTrusted(
                chain: Array<X509Certificate>,
                authType: String,
                host: String,
            ): List<X509Certificate> {
                val leaf = chain.firstOrNull()
                if (leaf != null && pinned != null && leaf.encoded.contentEquals(pinned)) {
                    leaf.checkValidity()
                    return chain.toList()
                }
                return systemExtensions.checkServerTrusted(chain, authType, host)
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
            // Диагностический лог Ygg-ноды держим в приватном каталоге
            // приложения (filesDir), а не в публичных Downloads: туда могут
            // попасть адреса пиров и сетевые сведения. Экспорт — по явному
            // действию пользователя, размер ограничен ротацией (4 МиБ).
            val f = File(context.filesDir, "ygg.log")
            rotateOversized(f)
            return f.absolutePath
        }

        private data class PeerResolution(
            val index: Int,
            val peers: List<String>,
            val resolved: Boolean,
        )

        private fun resolveYggPeers(source: List<String>, logPath: String): List<String> {
            if (source.isEmpty()) return source
            val dnsPool = java.util.concurrent.Executors.newFixedThreadPool(minOf(6, source.size))
            val completion =
                java.util.concurrent.ExecutorCompletionService<PeerResolution>(dnsPool)
            val resolved = arrayOfNulls<List<String>>(source.size)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
            var resolvedHosts = 0
            var addressCount = 0
            var completed = 0
            try {
                source.forEachIndexed { index, peer ->
                    completion.submit(java.util.concurrent.Callable<PeerResolution> {
                        try {
                            val uri = java.net.URI(peer)
                            val rawHost = uri.host
                            if (rawHost == null) {
                                PeerResolution(index, listOf(peer), false)
                            } else {
                                val host = rawHost.removeSurrounding("[", "]")
                                val addresses = java.net.InetAddress.getAllByName(host)
                                    .distinctBy { it.hostAddress }
                                    .sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
                                if (addresses.isEmpty()) {
                                    PeerResolution(index, listOf(peer), false)
                                } else {
                                    val suffix = peer.substringAfter("://").substringAfter(rawHost)
                                    val candidates = addresses.take(1).map { address ->
                                        val ip = address.hostAddress ?: ""
                                        val resolvedHost = if (address is java.net.Inet6Address) {
                                            "[${ip.substringBefore('%')}]"
                                        } else {
                                            ip
                                        }
                                        "${uri.scheme}://$resolvedHost$suffix"
                                    }
                                    PeerResolution(index, candidates, true)
                                }
                            }
                        } catch (_: Exception) {
                            PeerResolution(index, listOf(peer), false)
                        }
                    })
                }
                while (completed < source.size) {
                    val remaining = (deadline - System.nanoTime()).coerceAtLeast(0)
                    val task = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                    val result = task.get()
                    resolved[result.index] = result.peers
                    if (result.resolved) {
                        resolvedHosts += 1
                        addressCount += result.peers.size
                    }
                    completed += 1
                }
            } finally {
                dnsPool.shutdownNow()
            }
            val output = source.indices.flatMap { index ->
                resolved[index] ?: listOf(source[index])
            }.distinct()
            if (logPath.isNotEmpty()) runCatching {
                File(logPath).appendText(
                    "${System.currentTimeMillis()} peer bootstrap " +
                        "input=${source.size} resolved_hosts=$resolvedHosts addresses=$addressCount " +
                        "pending=${source.size - completed}\n",
                )
            }
            return output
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
            // Keep the TLS SNI query unchanged. Resolve all A and AAAA results
            // (IPv4 first for compatibility), not just one IPv4 address.
            val url = java.net.URI(baseUrl)
            val host = url.host.removeSurrounding("[", "]")
            val port = url.port.toLong()
            val privateKey = JSONObject(saved.decodeToString()).getString("PrivateKey")
            // Лог ноды — в приватном каталоге приложения (filesDir).
            val logPath = yggLogPath(context)
            val peerSource = tlsPeers.ifEmpty { rawPeers }.distinct()
            val routePrefs = context.getSharedPreferences("belka-ygg-routes", Context.MODE_PRIVATE)
            val routeKey = "peer-offset-" + baseUrl
            val baseOffset = routePrefs.getInt(routeKey, 0).coerceAtLeast(0)
            val candidateOffset = java.util.concurrent.atomic.AtomicInteger(baseOffset)
            val factory: (Int, Boolean) -> yggsocks.Proxy = { attempt, temporary ->
                val key = if (temporary) JSONObject(Yggsocks.generateIdentity().decodeToString()).getString("PrivateKey") else privateKey
                val drop = if (peerSource.isEmpty()) 0 else ((baseOffset.toLong() + attempt.toLong() * 8) % peerSource.size).toInt()
                candidateOffset.set(drop)
                val group = (peerSource.drop(drop) + peerSource.take(drop)).take(8)
                val peers = JSONArray(resolveYggPeers(group, ""))
                val settings = obj(
                    "PrivateKey" to key,
                    "Peers" to peers, "InterfacePeers" to JSONObject(), "Listen" to JSONArray(),
                    "MulticastInterfaces" to JSONArray(), "AllowedPublicKeys" to JSONArray(),
                    "GroupPassword" to "", "IfName" to "none", "IfMTU" to 65535,
                    "NodeInfoPrivacy" to true, "NodeInfo" to JSONObject(),
                )
                Yggsocks.start(settings.toString().toByteArray(), host, port)
            }
            // Старт ноды может падать на части устройств/версий Android
            // (старый quic-go стек, DNS, гонка с сетью): пробуем несколько
            // ротаций списка пиров, прежде чем сдаться вызывающему коду.
            var ygg: yggsocks.Proxy? = null
            var lastError: Exception? = null
            for (attempt in 0..8) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("Ygg start cancelled")
                try {
                    ygg = factory(attempt, false)
                    break
                } catch (error: Exception) {
                    lastError = error
                }
            }
            val node = ygg ?: throw (lastError ?: IOException("Ygg node failed to start"))
            return Connection(
                network, node, buildClient(node, cookies), cookies,
                factory, logPath, baseUrl, { routePrefs.edit().putInt(routeKey, candidateOffset.get()).apply() },
            )
        }
    }
}
