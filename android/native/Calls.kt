package space.djparkour.belka

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class VoicePlace(val id: Long, val name: String, val kind: String, val server: Long? = null)

internal class Calls(
    initialContext: Context, @Volatile private var network: Connection, private val identity: Identity,
    update: (String, JSONObject) -> Unit,
    // Кадры видео идут отдельным колбэком с сырыми байтами: раньше каждый кадр
    // гонялся через Base64-строку и JSONObject (лишние аллокации на 10+ fps).
    videoFrame: (Long, Int, ByteArray) -> Unit = { _, _, _ -> },
    private val rtcConfig: JSONObject = JSONObject(),
) : Closeable {
    // Activity пересоздаётся при возврате из многозадачности: старый Calls
    // переживает вместе с соединением, но колбэки должны указывать на новую
    // Activity, иначе события и кадры уходят в мёртвый объект.
    private val context = initialContext.applicationContext
    private var activity = java.lang.ref.WeakReference(initialContext as? android.app.Activity)
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "belka-calls-net").apply { isDaemon = true } }
    @Volatile private var update: (String, JSONObject) -> Unit = update
    @Volatile private var videoFrame: (Long, Int, ByteArray) -> Unit = videoFrame

    internal fun rebind(
        newContext: Context,
        newUpdate: (String, JSONObject) -> Unit,
        newFrame: (Long, Int, ByteArray) -> Unit,
    ) {
        activity = java.lang.ref.WeakReference(newContext as? android.app.Activity)
        update = newUpdate
        videoFrame = newFrame
    }

    @Volatile private var rtc: RtcAudio? = null
    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(AudioManager::class.java)
    private val routeWatcher = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) {
            // SCO-канал поднимается не мгновенно: повторяем переключение,
            // иначе гарнитура остаётся в простое, а звук идёт с телефона.
            main.post { if (place != null) applyAudioRoute() }
            main.postDelayed({ if (place != null) applyAudioRoute() }, 500)
            main.postDelayed({ if (place != null) applyAudioRoute() }, 1200)
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) {
            main.post { if (place != null) applyAudioRoute() }
        }
    }
    private var watchingRoutes = false
    private val sendQueue = ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, ArrayBlockingQueue(2),
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val keys = ConcurrentHashMap<Long, ByteArray>()
    private var socket: WebSocket? = null
    @Volatile private var media: WebSocket? = null
    @Volatile private var mediaReady = false
    @Volatile private var closed = false
    @Volatile var place: VoicePlace? = null
        private set
    var pending: VoicePlace? = null
        private set
    var outgoing = false
        private set
    var members: List<JSONObject> = emptyList()
        private set
    @Volatile var connected = false
        private set
    var muted = false
        private set
    // Выбор пользователя «я в муте» живёт между звонками и перезапусками
    // процесса: самопроизвольных анмьютов на resume/permission быть не должно.
    private val voicePrefs = context.getSharedPreferences("belka-voice", Context.MODE_PRIVATE)
    private var userMuted: Boolean = voicePrefs.getBoolean("muted", false)
    var deafened = false
        private set
    // По умолчанию звонок начинается с обычного (громкого) динамика.
    @Volatile var loudspeaker = true
        private set
    @Volatile var cameraOn = false
        private set
    @Volatile var screenOn = false
        private set
    @Volatile private var audio: VoiceAudio? = null
    private var microphoneAllowed = false
    private var priorAudioMode = AudioManager.MODE_NORMAL
    private var resumedTicket: String? = null
    private var roomVersion = 0L
    private var reconnectAttempts = 0
    @Volatile private var lastYggRestartAt = 0L
    // Continuous per-kind byte bucket (camera 280 KB/s, screen 240 KB/s):
    // keeps Yggdrasil upload bounded when the device encodes detailed frames.
    private val videoBudgetLock = Any()
    private var camBudgetAt = 0L
    private var camBudgetTokens = 0f
    private var scrBudgetAt = 0L
    private var scrBudgetTokens = 0f

    private fun allowVideoBudget(kind: Int, bytes: Int): Boolean {
        if (kind != 1 && kind != 2) return true
        val now = android.os.SystemClock.elapsedRealtime()
        val rate = if (kind == 1) 280f * 1024f else 240f * 1024f
        synchronized(videoBudgetLock) {
            var at = if (kind == 1) camBudgetAt else scrBudgetAt
            var tokens = if (kind == 1) camBudgetTokens else scrBudgetTokens
            if (at == 0L) { at = now; tokens = rate }
            tokens = minOf(rate, tokens + (now - at) / 1000f * rate)
            at = now
            if (tokens >= bytes) tokens -= bytes else {
                if (kind == 1) { camBudgetAt = at; camBudgetTokens = tokens } else { scrBudgetAt = at; scrBudgetTokens = tokens }
                return false
            }
            if (kind == 1) { camBudgetAt = at; camBudgetTokens = tokens } else { scrBudgetAt = at; scrBudgetTokens = tokens }
            return true
        }
    }

    private val connecting = java.util.concurrent.atomic.AtomicBoolean(false)

    fun connect() {
        if (closed || !connecting.compareAndSet(false, true)) return
        worker.execute {
            // /rtc-config требует cookie: читаем его после входа, на фоновом
            // потоке, и только потом поднимаем WebSocket — тогда ростер не
            // застанет WebRTC-приёмник неинициализированным.
            val config = if (rtcConfig.length() > 0) rtcConfig else runCatching { network.get("/rtc-config") as JSONObject }.getOrDefault(rtcConfig)
            val receiver = rtc ?: if (config.optString("mediaTransport") == "webrtc") {
                runCatching {
                    RtcAudio(context, config, { target, signal ->
                        voiceSignal(target, JSONObject().put("rtc", signal))
                    }) { id, ok ->
                        // WebRTC уже даёт звук этого участника: выключаем его
                        // копию из websocket-релея, чтобы не было двойного звука.
                        audio?.sourceVolume(id, if (ok) 0f else 1f)
                        update("rtc_state", obj("ok" to ok))
                    }
                }.onFailure { error -> android.util.Log.w("belka-rtc", "init failed: ${error.message}") }.getOrNull()
            } else null
            main.post {
                connecting.set(false)
                if (closed) { receiver?.close(); return@post }
                if (rtc !== receiver) rtc?.close()
                rtc = receiver
                socket = network.socket("/ws", object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) = dispatch(ws) {
                reconnectAttempts = 0
                connected = true
                place?.let { command("voice_join", it.id, controls()) }
                // Accept, не ушедший из-за мёртвого сокета в момент ответа: повторяем.
                acceptRetry?.let { destination ->
                    acceptRetry = null
                    if (command("call_accept", destination.id)) enter(destination, microphoneAllowed)
                }
                update("connected", obj())
                resumeActiveCall(ws)
            }
            override fun onMessage(ws: WebSocket, text: String) = dispatch(ws) {
                runCatching { JSONObject(text) }.getOrNull()?.let { event ->
                    val kind = event.optString("type")
                    val data = event.optJSONObject("data") ?: obj()
                    onEvent(kind, data)
                }
            }
            override fun onFailure(ws: WebSocket, error: Throwable, response: Response?) = offline(ws)
                override fun onClosed(ws: WebSocket, code: Int, reason: String) = offline(ws)
                })
            }
        }
    }

    private fun resumeActiveCall(ws: WebSocket) {
        if (place != null) return
        worker.execute {
            runCatching {
                val calls = (network.get("/calls") as JSONArray).objects()
                // Активный звонок — как раньше; недозвоненный (ringing) — второй
                // приоритет: без него перезапустившийся звонящий терял исходящее
                // состояние, и accept собеседника уезжал в никуда.
                calls.firstOrNull { it.optBoolean("participating") && it.optBoolean("active", true) }
                    ?: calls.firstOrNull { it.optBoolean("outgoing") || it.optBoolean("incoming") }
            }.onSuccess { active ->
                if (active == null) return@onSuccess
                val id = active.getLong("id")
                val isGroup = active.optBoolean("group")
                val conversations = (network.get("/conversations") as JSONArray).objects()
                val title = conversations.firstOrNull { it.optLong("id") == id }?.optString("name")
                    .orEmpty().ifBlank {
                        if (active.optBoolean("incoming")) active.optString("owner_name").ifBlank { L10n.t(R.string.belka_str_003) }
                        else if (isGroup) L10n.t(R.string.belka_str_004) else L10n.t(R.string.belka_str_003)
                    }
                main.post {
                    if (!closed && socket === ws && connected && place == null && (pending == null || (outgoing && pending?.id == id && active.optBoolean("participating") && active.optBoolean("active", true)))) {
                        val destination = VoicePlace(id, title, if (isGroup) "group" else "dm")
                        if (active.optBoolean("participating") && active.optBoolean("active", true)) {
                            pending = null
                            outgoing = false
                            join(destination, microphoneAllowed, true)
                        } else {
                            // Ringing после переподключения: восстанавливаем
                            // исходящий/входящий диалог, accept дойдёт — войдём.
                            pending = destination
                            outgoing = active.optBoolean("outgoing")
                            if (outgoing) {
                                main.postDelayed({
                                    if (pending === destination && outgoing) decline()
                                }, 30_000)
                            }
                            update("call_changed", obj())
                        }
                    }
                }
            }.onFailure { error ->
                main.post { if (!closed && socket === ws) update("voice_error", obj("message" to error.message)) }
            }
        }
    }

    private fun dispatch(ws: WebSocket, action: () -> Unit) {
        main.post {
            if (!closed && ws === socket) {
                // Один битый/неожиданный JSON с сервера не должен ронять
                // приложение на главном потоке: onEvent держит много getLong/getString.
                try {
                    action()
                } catch (error: Throwable) {
                    android.util.Log.e("BelkaCalls", "event failed", error)
                }
            }
        }
    }

    @Volatile private var swapping = false

    /**
     * Мягкий переход на другой адрес того же Ygg-туннеля: старый сокет
     * закрывается только когда создан новый, плейс и участники сохраняются.
     */
    fun failoverTo(connection: Connection) {
        if (closed || connection.network != Network.YGG) return
        swapping = true
        media?.cancel()
        media = null
        mediaReady = false
        socket?.cancel()
        socket = null
        network = connection
        connect()
        main.postDelayed({ swapping = false }, 8000)
    }

    private fun offline(ws: WebSocket) = dispatch(ws) {
        if (swapping || socket !== ws) return@dispatch
        socket = null
        connected = false
        update("connection_lost", obj())
        reconnectAttempts += 1
        // Если Ygg-нода умерла целиком (маршруты потеряны), переподключаться
        // через тот же SOCKS бесполезно: каждые третьи обрывы перезапускаем
        // ноду с ротацией пиров в фоне.
        // Рестарт ноды не чаще раза в 45 секунд: каждые ~15 секунд убивать ей
        // конвергенцию маршрутов нельзя (см. логи: циклы подключений без результата).
        val now = android.os.SystemClock.elapsedRealtime()
        if (network.network == Network.YGG && reconnectAttempts % 3 == 0 && now - lastYggRestartAt >= 45_000) {
            lastYggRestartAt = now
            val rotation = reconnectAttempts / 3
            val current = network
            kotlin.concurrent.thread(name = "belka-call-route") {
                if (current === network && !connected) current.restartYgg(rotation)
            }
        }
        val delay = minOf(30_000L, 1000L shl minOf(reconnectAttempts - 1, 5)) + kotlin.random.Random.nextLong(500L)
        main.postDelayed({ if (!closed && socket == null) connect() }, delay)
    }

    private fun command(type: String, id: Long, extra: JSONObject = obj()): Boolean =
        socket?.send(extra.put("type", type).put("conversation_id", id).toString()) == true

    private fun controls() = obj("muted" to muted, "deafened" to deafened, "audio_hq" to true)

    fun ring(destination: VoicePlace) {
        if (place != null || pending != null || !connected) return
        pending = destination
        outgoing = true
        command("call_invite", destination.id)
        update("call_changed", obj())
        main.postDelayed({
            if (pending === destination && outgoing) decline()
        }, 30_000)
    }

    fun addFriendToCall(username: String) {
        val destination = place ?: return
        command("call_add", destination.id, obj("username" to username))
    }

    // Accept, не ушедший в мёртвый сокет: повторим при следующем onOpen.
    private var acceptRetry: VoicePlace? = null

    fun accept(allowedMic: Boolean) {
        val destination = pending ?: return
        if (!command("call_accept", destination.id)) {
            acceptRetry = destination
            socket?.cancel()
            socket = null
            connected = false
            main.postDelayed({ if (!closed) connect() }, 400)
            return
        }
        enter(destination, allowedMic)
    }

    fun decline() {
        val destination = pending ?: return
        command(if (outgoing) "call_cancel" else "call_decline", destination.id)
        pending = null
        outgoing = false
        update("call_changed", obj())
    }

    fun join(destination: VoicePlace, allowedMic: Boolean, existingCall: Boolean = false) {
        if (place?.id == destination.id) { update("call_changed", obj()); return }
        if (place != null) hangup()
        if (!connected) { update("voice_error", obj("message" to L10n.t(R.string.belka_str_005))); return }
        if (existingCall) command("call_join", destination.id)
        enter(destination, allowedMic)
    }

    private fun enter(destination: VoicePlace, allowedMic: Boolean) {
        val starting = place == null
        pending = null
        outgoing = false
        place = destination
        microphoneAllowed = allowedMic
        muted = !allowedMic || userMuted
        deafened = false
        if (starting) {
            priorAudioMode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            manager.registerAudioDeviceCallback(routeWatcher, main)
            watchingRoutes = true
            if (android.os.Build.VERSION.SDK_INT >= 31 &&
                context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                activity.get()?.requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 13)
            }
            applyAudioRoute()
            // При принятии входящего звонка BT-устройство может ещё не
            // переключиться — повторяем после установки режима звонка.
            main.postDelayed({ if (place != null) applyAudioRoute() }, 350)
            main.postDelayed({ if (place != null) applyAudioRoute() }, 1000)
            audio = VoiceAudio(::sendAudio, { main.post { update("audio_error", obj()) } }, onSpeaking = { speaking ->
                val room = place?.id
                if (room != null) {
                    socket?.send(obj("type" to "voice_activity", "conversation_id" to room, "speaking" to speaking).toString())
                }
            })
        }
        audio?.muted = muted
        if (allowedMic) audio?.microphone()
        command("voice_join", destination.id, controls())
        update("call_changed", obj())
    }

    fun permission(allowed: Boolean) {
        val wasAllowed = microphoneAllowed
        microphoneAllowed = allowed
        if (place != null && allowed) {
            // Разрешение пришло первый раз — возвращаем выбор пользователя,
            // а не насильно анмьютим (раньше это и было самовольным анмьютом).
            if (!wasAllowed) muted = userMuted
            audio?.muted = muted
            audio?.microphone()
            place?.let { command("voice_controls", it.id, controls()) }
            update("call_changed", obj())
        }
    }

    fun toggleMic() {
        if (!microphoneAllowed) return
        muted = !muted
        userMuted = muted
        runCatching { voicePrefs.edit().putBoolean("muted", userMuted).apply() }
        audio?.muted = muted
        place?.let { command("voice_controls", it.id, controls()) }
        update("call_changed", obj())
    }

    fun toggleSpeaker() {
        loudspeaker = !loudspeaker
        applyAudioRoute()
        update("call_changed", obj())
    }

    @Suppress("DEPRECATION")
    private fun applyAudioRoute() {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            runCatching {
                val devices = manager.availableCommunicationDevices
                val wired = devices.firstOrNull { it.type in listOf(
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_USB_DEVICE) }
                val bluetooth = devices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET }
                    ?: devices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                val speaker = devices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                val earpiece = devices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                // A connected headset takes priority; otherwise respect speaker/earpiece choice.
                val selected = wired ?: bluetooth ?: if (loudspeaker) speaker else earpiece
                if (selected != null) manager.setCommunicationDevice(selected)
            }
        } else {
            val hasBluetooth = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            if (hasBluetooth) {
                manager.startBluetoothSco()
                manager.isBluetoothScoOn = true
            } else {
                manager.isBluetoothScoOn = false
                manager.isSpeakerphoneOn = loudspeaker
            }
        }
    }

    fun refreshAudioRoute() {
        if (place != null) {
            applyAudioRoute()
            if (microphoneAllowed) audio?.microphone()
        }
    }

    fun reconnectIfNeeded() {
        if (!closed && !connected && socket == null) connect()
    }

    fun sendVideoFrame(kind: Int, jpeg: ByteArray) {
        val channel = media ?: return
        val room = place?.id ?: return
        if (!mediaReady || jpeg.isEmpty() || jpeg.size > 55 * 1024) return
        val payload = if (kind == 3) {
            if (jpeg.size != 960) return
            VoiceCodec.encode(jpeg, 3)
        } else jpeg
        if (!allowVideoBudget(kind, payload.size)) return
        for (id in activeParticipants) {
            val key = keys[id] ?: continue
            // Один битый ключ/пир не должен ронять сендер-поток камеры/экрана
            // и душить отправку остальным участникам.
            val encrypted = runCatching { identity.encodeMedia(key, room, id, kind, payload).toByteString() }.getOrNull() ?: continue
            // Видео при отставании теряем сразу, чтобы очередь сокета
            // не задерживала голосовые пакеты позади кадров. Звук экрана (kind 3) —
            // это аудио: у него порог микрофона (256 КБ), иначе кадры демки в очереди
            // полностью душат звук и он слышен только короткими всплесками.
            val limit = if (kind == 3) 4_000 else 2_000
            runCatching { if (channel.queueSize() < limit) channel.send(encrypted) }
        }
    }

    fun setCameraOn(on: Boolean) {
        if (cameraOn == on) return
        cameraOn = on
        broadcastVideoState()
    }

    fun setScreenOn(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        broadcastVideoState()
    }

    private fun voiceSignal(target: Long, signal: JSONObject) {
        val room = place?.id ?: return
        socket?.send(
            obj("type" to "voice_signal", "conversation_id" to room, "target_user" to target, "signal" to signal).toString()
        )
    }

    // Последний отправленный каждому участнику media-статус и кому уже
    // отправлен screen_watch: broadcast дёргается на каждый presence,
    // а реально состояние меняют camera/screen toggle и вход новых людей.
    private val sentMediaState = ConcurrentHashMap<Long, String>()
    private val screenWatchSent = ConcurrentHashMap.newKeySet<Long>()

    // Веб-клиент показывает плитки только по нашему media-сигналу и шлёт
    // демку экрана только тому, кто прислал screen_watch. Без этих
    // сигналов ПК не видит наши камеру/экран, а мы — демку ПК.
    private fun broadcastVideoState() {
        val sig = "${if (cameraOn) 1 else 0}${if (screenOn) 1 else 0}"
        val targets = (activeParticipants + members.map { it.optLong("user_id") }).distinct()
            .filter { it != identity.id && it != 0L }
        for (id in targets) {
            if (sentMediaState.put(id, sig) != sig) {
                voiceSignal(id, obj("type" to "media", "camera" to cameraOn, "screen" to screenOn))
            }
        }
    }

    private fun sendScreenWatchTo(target: Long) {
        if (target != identity.id && target != 0L && screenWatchSent.add(target)) {
            voiceSignal(target, obj("type" to "screen_watch", "enabled" to true))
        }
    }

    fun toggleDeafen() {
        deafened = !deafened
        audio?.deafened = deafened
        place?.let { command("voice_controls", it.id, controls()) }
        update("call_changed", obj())
    }

    fun participantMuted(user: Long, value: Boolean) { audio?.sourceMuted(user, value) }
    fun participantVolume(user: Long, value: Float) { audio?.sourceVolume(user, value) }

    fun hangup() {
        place?.let { command(if (it.server == null) "call_end" else "voice_leave", it.id) }
        clearRoom()
        update("call_changed", obj())
    }

    private fun clearRoom() {
        roomVersion++
        cameraOn = false
        screenOn = false
        place = null
        members = emptyList()
        activeParticipants = emptyList()
        keys.clear()
        sentMediaState.clear()
        screenWatchSent.clear()
        mediaReady = false
        val previous = media
        media = null
        previous?.cancel()
        resumedTicket = null
        acceptRetry = null
        if (android.os.Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
        else {
            @Suppress("DEPRECATION")
            run {
                manager.isBluetoothScoOn = false
                manager.stopBluetoothSco()
                manager.isSpeakerphoneOn = false
            }
        }
        if (watchingRoutes) {
            manager.unregisterAudioDeviceCallback(routeWatcher)
            watchingRoutes = false
        }
        if (audio != null) manager.mode = priorAudioMode
        audio?.close()
        audio = null
        rtc?.close()
        rtc = null
    }

    private fun onEvent(type: String, data: JSONObject) {
        val id = data.optLong("conversation_id")
        when (type) {
            "call_incoming" -> {
                if (place == null && pending == null) {
                    val group = data.optBoolean("group")
                    val caller = data.optString("caller_name")
                    val title = data.optString("title", L10n.t(R.string.belka_str_004))
                    pending = VoicePlace(
                        id,
                        if (group) "$caller · $title" else caller,
                        if (group) "group" else "dm")
                    outgoing = false
                }
            }
            "call_accepted", "call_available" -> if (outgoing) pending?.takeIf { it.id == id }?.let { enter(it, microphoneAllowed) }
            "call_moved" -> if (place?.id == data.optLong("previous_id")) {
                media?.cancel()
                media = null
                mediaReady = false
                keys.clear()
                roomVersion++
                place = VoicePlace(id, data.optString("title", L10n.t(R.string.belka_str_004)), "group")
                command("voice_join", id, controls())
            }
            "call_accepted_elsewhere" -> {
                // Тот же аккаунт принял звонок с другого устройства (ПК/телефон):
                // сбрасываем pending — NativeActivity по этому следом остановит
                // рингтон и закроет входящий диалог. У принявшего устройства
                // pending уже null (enter()), ему событие безразлично.
                if (pending?.id == id && !outgoing) pending = null
            }
            "call_cancelled", "call_declined", "call_ended", "call_left",
            "voice_replaced", "voice_error" -> {
                if (swapping && type == "voice_replaced") return
                if (pending?.id == id) { pending = null; outgoing = false }
                if (place?.id == id) clearRoom()
            }
            "call_error" -> {
                // Ошибка добавления в звонок — не завершение звонка: раньше
                // любой call_error закрывал разговор у нажавшего «+».
                if (data.optString("action") != "call_add") {
                    if (pending?.id == id) { pending = null; outgoing = false }
                    if (place?.id == id) clearRoom()
                }
            }
            "voice_roster" -> if (place?.id == id) {
                // getString("media_ticket") + !! роняли приложение, если сервер
                // прислал ростер без билета (reconnect-гонка): теперь без билета
                // просто не переподключаем медиа, звонок не падает.
                val ticket = data.optString("media_ticket").takeIf { it.isNotBlank() }
                if (ticket != null && ticket != resumedTicket) audio?.reset()
                if (ticket != null) {
                    val alreadyConnected = resumedTicket == ticket && mediaReady
                    resumedTicket = ticket
                    if (!alreadyConnected) connectMedia(id, ticket)
                }
                refreshKeys(id)
                broadcastVideoState()
                data.optJSONArray("users")?.let { users ->
                    val ids = (0 until users.length()).map { users.optLong(it) }.filter { it != 0L }
                    activeParticipants = ids.filter { it != identity.id }
                    for (id in ids) sendScreenWatchTo(id)
                    rtc?.onRoster(ids, identity.id)
                }
            }
            "voice_signal" -> if (place?.id == id) {
                val from = data.optLong("from_user")
                val payload = data.optJSONObject("signal")?.optJSONObject("rtc")
                if (from != 0L && payload != null) {
                    rtc?.onSignal(from, payload)
                }
            }
            "voice_presence" -> if (place?.id == id) {
                members = data.optJSONArray("members")?.objects().orEmpty()
                activeParticipants = members.filterNot { it.optBoolean("reconnecting") }
                    .map { it.optLong("user_id") }.filter { it != 0L && it != identity.id }
                audio?.muted = muted || members.any { it.optLong("user_id") == identity.id && it.optBoolean("admin_muted") }
                broadcastVideoState()
                for (other in activeParticipants) sendScreenWatchTo(other)
            }
            "voice_user_joined" -> if (place?.id == id) {
                val joined = data.optLong("user_id")
                if (joined != 0L && joined != identity.id) activeParticipants = (activeParticipants + joined).distinct()
                refreshKeys(id)
                broadcastVideoState()
                sendScreenWatchTo(data.optLong("user_id"))
            }
            "voice_user_left" -> if (place?.id == id) {
                val user = data.optLong("user_id")
                activeParticipants = activeParticipants.filter { it != user }
                keys.remove(user)
                sentMediaState.remove(user)
                screenWatchSent.remove(user)
                audio?.remove(user)
                audio?.remove(user * 10 + 3)
                rtc?.remove(user)
            }
            "voice_speaking" -> if (place?.id == id) {
                // Лёгкое событие вместо полного ростера: только флаг говорящего.
                val uid = data.optLong("user_id")
                val speaking = data.optBoolean("speaking")
                members = members.map { member ->
                    if (member.optLong("user_id") == uid) {
                        JSONObject(member.toString()).put("speaking", speaking)
                    } else member
                }
            }
        }
        update(type, data)
    }

    fun prepareMicrophone(allowed: Boolean) { microphoneAllowed = allowed }

    private fun refreshKeys(room: Long, attempt: Int = 0) {
        val revision = roomVersion
        worker.execute {
            runCatching {
                val rows = (network.get("/conversations/$room/keys") as JSONArray).objects()
                // Битый ряд ключей не должен ронять весь набор: пропускаем его.
                rows.mapNotNull { row ->
                    val id = row.optLong("user_id")
                    if (id == 0L || id == identity.id) null
                    else runCatching { id to identity.pair(row) }.getOrNull()
                }.associate { it }
            }.onSuccess { next ->
                main.post { if (!closed && revision == roomVersion && place?.id == room) keys.putAll(next) }
            }.onFailure { error -> main.post {
                if (!closed && revision == roomVersion && place?.id == room) {
                    if (attempt < 4) main.postDelayed({
                        if (!closed && revision == roomVersion && place?.id == room) refreshKeys(room, attempt + 1)
                    }, 800L * (attempt + 1))
                    else update("voice_key_error", obj("message" to error.message))
                }
            } }
        }
    }

    private fun connectMedia(room: Long, ticket: String) {
        mediaReady = false
        mediaParticipants = null
        audio?.reset()
        media?.cancel()
        media = network.socket("/voice-media/$room", object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { ws.send(ticket) }
            override fun onMessage(ws: WebSocket, text: String) {
                if (media === ws && text == "ready") {
                    mediaReady = true
                    main.post { if (media === ws) update("media_ready", obj()) }
                } else if (media === ws && text.startsWith("peers:")) {
                    val peers = text.removePrefix("peers:").split(",").mapNotNull { entry ->
                        val parts = entry.split(":")
                        val id = parts.firstOrNull()?.toLongOrNull() ?: return@mapNotNull null
                        id to (parts.getOrNull(1) == "1")
                    }.toMap()
                    val missing = peers.keys.any { !keys.containsKey(it) }
                    mediaParticipants = peers
                    if (missing) main.post { if (media === ws) refreshKeys(room) }
                }
            }
            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (media !== ws || !mediaReady || bytes.size !in 38..(55 * 1024 + 37)) return
                val packet = bytes.toByteArray()
                val source = ByteBuffer.wrap(packet).long
                val kind = packet[8].toInt()
                if (kind !in 0..3) return
                val key = keys[source] ?: return
                runCatching { identity.decodeMedia(key, room, source, kind, packet) }
                    .onSuccess { frame ->
                        if (media !== ws) return@onSuccess
                        when (kind) {
                            0 -> VoiceCodec.decode(frame, 0)?.let { audio?.receive(source, it) }
                            // Звук экрана идёт отдельным потоком 24 кГц, чтобы
                            // не перемешиваться с микрофоном того же человека.
                            3 -> VoiceCodec.decode(frame, 3)?.let { audio?.receive(source * 10 + 3, it) }
                            else -> videoFrame(source, kind, frame)
                        }
                    }
            }
            override fun onFailure(ws: WebSocket, error: Throwable, response: Response?) = retryMedia(ws, room, ticket)
            override fun onClosed(ws: WebSocket, code: Int, reason: String) = retryMedia(ws, room, ticket)
        })
    }

    private fun retryMedia(ws: WebSocket, room: Long, ticket: String, attempts: Int = 0) {
        if (attempts >= 10 || !connected) return
        main.postDelayed({
            if (!closed && media === ws && resumedTicket == ticket && place?.id == room) {
                if (connected) connectMedia(room, ticket) else retryMedia(ws, room, ticket, attempts + 1)
            }
        }, 1000L + attempts * 200L)
    }

    private fun sendAudio(frame: ByteArray) {
        val channel = media ?: return
        val room = place?.id ?: return
        if (!mediaReady || channel.queueSize() > 12_000) return
        val compressed = VoiceCodec.encode(frame, 0)
        val queuedAt = android.os.SystemClock.elapsedRealtime()
        sendQueue.execute {
            if (android.os.SystemClock.elapsedRealtime() - queuedAt > 120L) return@execute
            if (channel !== media || !mediaReady || channel.queueSize() > 12_000) return@execute
            // Only send to peers who actually have a voice seat.
            val peers = mediaParticipants ?: activeParticipants.associateWith { false }
            for (id in peers.keys) {
                val key = keys[id] ?: continue
                val encrypted = runCatching { identity.encodeMedia(key, room, id, 0, compressed).toByteString() }.getOrNull() ?: continue
                runCatching { channel.send(encrypted) }
            }
        }
    }

    @Volatile private var activeParticipants: List<Long> = emptyList()
    @Volatile private var mediaParticipants: Map<Long, Boolean>? = null

    override fun close() {
        closed = true
        socket?.cancel()
        socket = null
        clearRoom()
        sendQueue.shutdownNow()
        worker.shutdownNow()
        activity.clear()
    }
}
