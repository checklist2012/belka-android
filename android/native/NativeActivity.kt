package space.djparkour.belka

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.projection.MediaProjectionManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors

class NativeActivity : Activity() {
    internal val worker = Executors.newSingleThreadExecutor()
    private val connectWorker = Executors.newSingleThreadExecutor()
    private var connectFuture: java.util.concurrent.Future<*>? = null
    @Volatile private var connectingCandidate: Connection? = null
    private var yggWatchdogThread: Thread? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private fun watchNetworkChanges() {
        if (networkCallback != null) return
        val manager = getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                mainHandler.post { if (!isDestroyed) calls?.reconnectIfNeeded() }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
    }

    private fun cancelConnect() {
        connectFuture?.cancel(true)
        connectFuture = null
        val candidate = connectingCandidate
        connectingCandidate = null
        if (candidate != null) {
            candidate.cancelRequests()
            kotlin.concurrent.thread(name = "belka-cancel-connect", isDaemon = true) { runCatching { candidate.close() } }
        }
    }

    private fun checkConnect(attempt: Long) {
        if (serial != attempt || Thread.currentThread().isInterrupted || isDestroyed)
            throw InterruptedException("Connection superseded")
    }
    private val attachmentWorker = Executors.newSingleThreadExecutor()
    private val videoFrames = VideoFrames()
    // Списки (чаты/друзья/серверы) не должны стоять в очереди за connect() и звонками.
    internal val netWorker = Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "belka-net").apply { isDaemon = true }
    }
    internal val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    internal val presenceRefresh = Runnable {
        val current = page
        if (current is Page.Directory) {
            if (current.type == L10n.t(R.string.belka_str_040)) refreshChatList() else show(current)
        } else if (current is Page.Members) show(current)
    }
    internal val prefs by lazy { getSharedPreferences("belka-native", MODE_PRIVATE) }
    @Volatile internal var connection: Connection? = null
    @Volatile internal var identity: Identity? = null
    @Volatile internal var calls: Calls? = null
    internal var network = Network.CLEAR
    @Volatile internal var serial = 0L
    @Volatile private var attachmentRevision = 0L
    @Volatile internal var page: Page = Page.Login
    internal val history = ArrayDeque<Page>()
    internal var incoming: AlertDialog? = null
    internal var incomingId: Long? = null
    internal var returnButton: Button? = null
    internal var peopleList: LinearLayout? = null
    internal val videoViews = java.util.concurrent.ConcurrentHashMap<Long, ImageView>()
    internal var roleColors = mapOf<Long, Int>()
    internal var roleColorServerId: Long? = null
    internal var micButton: Button? = null
    internal var earsButton: Button? = null
    internal var cameraButton: Button? = null
    internal var screenButton: Button? = null
    internal var speakerButton: Button? = null
    internal var cameraCapturer: CameraCapturer? = null
    internal var screenCapturer: ScreenCapturer? = null
    internal var pendingCamera = false
    internal var cameraFront = false
    internal var callLabel: TextView? = null
    internal var ringtone: android.media.MediaPlayer? = null
    internal var notifPlayer: android.media.MediaPlayer? = null
    internal var rtcConfig: JSONObject = JSONObject()
    internal var rtcStateOk: Boolean? = null
    internal var yggWatchdogStarted = false
    internal var yggWatchdogAttempt = 0
    internal var voiceRecorder: MediaRecorder? = null
    internal var voiceFile: java.io.File? = null
    internal var voiceStartedAt = 0L
    internal var voiceTimerRunnable: Runnable? = null
    internal var voiceBarView: LinearLayout? = null
    internal var voiceTimerView: TextView? = null
    internal var voicePlayer: MediaPlayer? = null
    internal var voicePlayingId: Long = -1
    internal var voicePrepared = false
    internal var voiceTmpFile: java.io.File? = null

    // ── Обновления Android-клиента ──────────────────────────────────────
    // Выбранный инстанс сервера (свой или из списка): URL + отображаемое имя.
    internal var chosenInstanceName: String = ""
    internal var transportUrl: String = ""
    // Последний загруженный список инстансов по сетям: фолбэк при недоступности выбранного.
    internal var instanceCache: Map<Network, List<Pair<String, String>>> = emptyMap()
    internal var pendingRestorePage: Page? = null
    internal var pendingChatOpen: Long = -1
    // Точный текст своих сообщений: используется, если расшифровка own-конверта
    // не удалась (эмодзи в таком сообщении иначе пропадали из своего пузыря).
    internal val ownDraftCache = object : LinkedHashMap<Long, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean = size > 256
    }
    private val chatDrafts = object : LinkedHashMap<Long, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean = size > 128
    }
    private data class MessageRetry(val content: String, val id: String, val at: Long)
    private val messageRetries = LinkedHashMap<Long, MessageRetry>()
    private var currentComposer: android.widget.EditText? = null

    private data class Retained(
        val connection: Connection?, val identity: Identity?, val calls: Calls?,
        val page: Page, val history: ArrayDeque<Page>,
        val chosenInstanceName: String, val transportUrl: String,
        val instanceCache: Map<Network, List<Pair<String, String>>>,
        val drafts: Map<Long, String>, val retries: Map<Long, MessageRetry>,
    )

    override fun onRetainNonConfigurationInstance(): Any? = Retained(
        connection, identity, calls, page, ArrayDeque(history),
        chosenInstanceName, transportUrl, instanceCache,
        LinkedHashMap(chatDrafts), LinkedHashMap(messageRetries),
    )
    internal var updateLatestCode = 0L
    internal var updateLatestName = ""
    internal var updateLatestSha = ""
    internal var updateLatestSize = 0L
    internal var updateChecked = false
    internal var updatePromptShown = false
    internal var updateDownloading = false
    @Volatile private var updateCancel = false
    internal var updatePendingInstall = false
    internal var updateStatusView: TextView? = null
    internal var updateActionButton: Button? = null
    internal val voiceCache = HashMap<Long, ByteArray>()
    internal val listenedVoices = HashSet<Long>()
    internal val voiceButtons = java.util.concurrent.ConcurrentHashMap<Long, Button>()

    internal var expandedUserId: Long? = null
    internal var expandedKind: Int = 1
    internal val latestFrames = java.util.concurrent.ConcurrentHashMap<Long, android.graphics.Bitmap>()
    internal val frameTimes = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    // Кадры, ждущие UI-потока: при перестройке плейтов (поворот) очередь
    // runOnUiThread раньше забивалась десятками битмапов по 2 МБ.
    internal val pendingFrames = java.util.concurrent.ConcurrentHashMap<Long, android.graphics.Bitmap>()
    internal val framePosted = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    internal var callTicker: Runnable? = null
    internal var refreshing = false
    internal var chatDotsRunnable: Runnable? = null
    private val bubbleTimeFormat = SimpleDateFormat("dd.MM.yy HH:mm", Locale.getDefault())
    private val inviteCodeRegex = Regex("""(?:invite=|/invites/)([A-Za-z0-9_-]+)""")
    internal var refreshAgain = false
    internal var isAdmin = false
    internal var myDisplayName = ""
    internal val conversationActivity = mutableMapOf<Long, Long>()
    internal var chatListView: ListView? = null
    internal var cachedChatRows: List<JSONObject> = emptyList()
    internal var cachedFriends: List<JSONObject> = emptyList()
    internal var chatListOnTap: ((Int) -> Unit)? = null
    internal var callForeground = false
    internal var totpEnabled = false
    internal var messageAdapter: ArrayAdapter<ChatMessage>? = null
    internal var messageView: ListView? = null
    internal var hasMoreChatMessages = false
    internal var replyTarget: ChatMessage? = null
    internal var replyBannerView: TextView? = null
    internal var replyBannerContainer: View? = null
    internal var loadingOlderMessages = false
    internal var settingsScroll: ScrollView? = null
    // Акцент живёт внутри темы — отдельного выбора цвета больше нет.
    internal var accent: Int
        get() = BelkaStyle.accent
        set(value) { BelkaStyle.accent = value }
    // Resolve localized labels only when used: Activity fields are initialized
    // before L10n.app is assigned, which previously produced empty labels.
    internal fun permissionDefs() = listOf(
        "manage_server" to L10n.t(R.string.belka_str_019),
        "manage_roles" to L10n.t(R.string.belka_str_020),
        "manage_channels" to L10n.t(R.string.belka_str_021),
        "invite" to L10n.t(R.string.belka_str_022),
        "kick" to L10n.t(R.string.belka_str_023),
        "ban" to L10n.t(R.string.belka_str_024),
        "send_messages" to L10n.t(R.string.belka_str_025),
        "join_voice" to L10n.t(R.string.belka_str_026),
    )

    internal data class ChatMessage(
        val author: String, val body: String, val timestamp: Long, val own: Boolean,
        val userId: Long = 0, val authorColor: Int = BelkaStyle.ink, val serverId: Long? = null,
        val id: Long = 0,
        val authorEmoji: String = "",
        val reactions: List<JSONObject> = emptyList(),
        val replyPreview: String? = null,
        val replyToId: Long? = null,
        val systemStatus: String? = null,
        val systemGroup: Boolean = false,
        val systemDuration: Long = 0,
        val systemCallerId: Long = 0,
        val systemCallerName: String = "",
    )
    internal data class DirectoryRow(
        val title: String, val detail: String, val icon: BelkaIcon, val avatar: String = "",
        val titleColor: Int = BelkaStyle.ink,
        val unread: Int = 0,
    )
    internal sealed interface Page {
        data object Login : Page
        data class Directory(val type: String) : Page
        data class Server(val id: Long, val name: String) : Page
        data class Members(val id: Long, val name: String) : Page
        data class Chat(val place: VoicePlace) : Page
        data object Call : Page
        data class InstancePick(val network: Network) : Page
        data object Settings : Page
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(L10n.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        L10n.app = this
        myDisplayName = prefs.getString("myDisplayName", "").orEmpty()
        super.onCreate(savedInstanceState)
        watchNetworkChanges()
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        BelkaStyle.applyTheme(prefs.getInt("theme", 0))
        window.statusBarColor = BelkaStyle.background
        window.navigationBarColor = BelkaStyle.background
        cameraFront = prefs.getBoolean("cameraFront", false)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::goBack,
        )
        // Activity пересоздана, но процесс жив: используем живое соединение
        // и состояние интерфейса — без переподключения к Ygg и без списка инстансов.
        (lastNonConfigurationInstance as? Retained)?.let { state ->
            connection = state.connection
            network = connection?.network ?: Network.CLEAR
            identity = state.identity
            calls = state.calls
            page = state.page
            history.clear(); history.addAll(state.history)
            chosenInstanceName = state.chosenInstanceName
            transportUrl = state.transportUrl
            instanceCache = state.instanceCache
            chatDrafts.putAll(state.drafts)
            messageRetries.putAll(state.retries)
            calls?.rebind(this, ::event, ::handleVideoFrame)
            startYggWatchdog()
            // Смена языка пересоздаёт активити: onDestroy остановил рингтон,
            // а входящий звонок жил в сохранённом Calls. Показываем его заново.
            calls?.let { client ->
                if (client.pending != null && !client.outgoing && !isFinishing && !isDestroyed) {
                    incomingId = null
                    callPrompt(client)
                }
            }
            show(page)
            return
        }
        pendingRestorePage = savedInstanceState?.getString("belka_page")?.let(::pageFromTag)
        if (intent?.action == "belka_open_chat") {
            pendingChatOpen = intent.getLongExtra("conversation_id", -1)
        }
        val saved = prefs.getString("network", null)
        if (saved == null) {
            choose()
        } else {
            val target = Network.valueOf(saved)
            val (url, name) = instanceFor(target)
            connect(target, url, name)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("belka_page", pageTag(page))
    }

    internal fun pageTag(p: Page): String = when (p) {
        Page.Login -> "login"
        is Page.Directory -> "dir"
        is Page.Server -> "server:${p.id}"
        is Page.Members -> "members:${p.id}"
        is Page.Chat -> "chat:${p.place.id}|${p.place.name}|${p.place.kind}|${p.place.server}"
        Page.Call -> "call"
        is Page.InstancePick -> "pick:${p.network.name}"
        Page.Settings -> "settings"
    }

    internal fun pageFromTag(tag: String): Page = runCatching {
        val parts = tag.split(":", limit = 2)
        when (parts[0]) {
            "dir" -> Page.Directory(L10n.t(R.string.belka_str_040))
            "server" -> Page.Server(parts[1].toLong(), "")
            "members" -> Page.Members(parts[1].toLong(), "")
            "chat" -> {
                val p = parts[1].split("|")
                Page.Chat(VoicePlace(p[0].toLong(), p[1], p[2], p.getOrNull(3)?.toLongOrNull()))
            }
            "call" -> Page.Call
            "pick" -> Page.InstancePick(Network.valueOf(parts[1]))
            "settings" -> Page.Settings
            else -> Page.Directory(L10n.t(R.string.belka_str_040))
        }
    }.getOrElse { Page.Directory(L10n.t(R.string.belka_str_040)) }

    internal fun instanceFor(network: Network): Pair<String, String> {
        val key = network.name.lowercase()
        val url = prefs.getString("inst_${key}_url", null)?.takeIf(String::isNotBlank) ?: network.url
        val name = prefs.getString("inst_${key}_name", null)?.takeIf(String::isNotBlank) ?: ""
        return url to name
    }

    internal fun saveInstance(network: Network, url: String, name: String) {
        val key = network.name.lowercase()
        prefs.edit()
            .putString("inst_${key}_url", url)
            .putString("inst_${key}_name", if (url == network.url) "" else name)
            .apply()
    }

    internal data class CustomInstance(val name: String, val url: String, val network: String)

    internal fun customInstances(): List<CustomInstance> = runCatching {
        val arr = JSONArray(prefs.getString("inst_custom_v1", "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            CustomInstance(o.optString("name"), o.optString("url"), o.optString("network"))
                .takeIf { it.url.isNotBlank() }
        }
    }.getOrDefault(emptyList())

    internal fun saveCustomInstance(network: Network, name: String, url: String) {
        val arr = JSONArray(prefs.getString("inst_custom_v1", "[]") ?: "[]")
        val next = JSONArray()
        for (c in customInstances()) {
            if (c.url.trimEnd('/') != url) next.put(obj("name" to c.name, "url" to c.url, "network" to c.network))
        }
        next.put(obj("name" to name, "url" to url, "network" to network.name))
        prefs.edit().putString("inst_custom_v1", next.toString()).apply()
    }

    internal fun connect(
        next: Network, instanceUrl: String? = null, instanceName: String = "",
        afterConnect: ((Network, String, String) -> Unit)? = null,
    ) {
        val previous = connection
        cancelConnect()
        chatDrafts.clear()
        messageRetries.clear()
        currentComposer = null
        calls?.close()
        calls = null
        if (callForeground) {
            stopService(Intent(this, CallService::class.java))
            callForeground = false
        }
        connection = null
        identity = null
        history.clear()
        page = Page.Login
        val attempt = ++serial
        center(L10n.t(R.string.belka_fmt_003, next.label))
        connectingCandidate = previous
        connectFuture = connectWorker.submit {
            // Тот же транспорт (та же сеть, нода уже сошлась): не гасим
            // предыдущее соединение, а переиспользуем транспорт под новый адрес.
            val reusable = previous?.takeIf {
                it.network == next && (next == Network.CLEAR || (it.yggConverged && it.baseUrl == (instanceUrl ?: instanceFor(next).first)))
            }
            if (reusable == null) previous?.close()
            var live: Connection? = null
            try {
                checkConnect(attempt)
                var target = next
                val urlForNext = instanceUrl ?: instanceFor(next).first
                var usedUrl = urlForNext
                var usedInstanceName = instanceName
                val reuseSameUrl = reusable != null && reusable.baseUrl == urlForNext
                live = when {
                    reusable == null -> Connection.start(this, target, urlForNext)
                    reuseSameUrl -> reusable
                    else -> reusable.retarget(urlForNext)
                }
                checkConnect(attempt)
                connectingCandidate = live
                try {
                    if (!reuseSameUrl) {
                        if (target == Network.YGG) awaitYgg(live, attempt) else require(live.probe()) { L10n.t(R.string.belka_str_027) }
                    }
                    if (target == Network.YGG) live.markYggReady()
                } catch (error: Exception) {
                    checkConnect(attempt)
                    if (target == Network.CLEAR) {
                        live.close()
                        target = Network.YGG
                        usedUrl = instanceFor(Network.YGG).first
                        usedInstanceName = instanceFor(Network.YGG).second
                        runOnUiThread { if (serial == attempt) center(L10n.t(R.string.belka_str_028)) }
                        if (previous !== null && previous !== live) previous.close()
                        live = Connection.start(this, target, usedUrl)
                        checkConnect(attempt)
                        connectingCandidate = live
                        awaitYgg(live, attempt)
                        live.markYggReady()
                    } else {
                        // A different instance has a different account database; require explicit selection.
                        throw error
                    }
                }
                checkConnect(attempt)
                val ready = live
                val nextRtcConfig = runCatching { ready.get("/rtc-config") as JSONObject }.getOrDefault(JSONObject())
                checkConnect(attempt)
                val previousIdentity = if (afterConnect == null) restore(ready) else null
                checkConnect(attempt)
                runOnUiThread {
                    if (serial != attempt || isDestroyed) kotlin.concurrent.thread(name = "belka-close") { ready.close() }
                    else {
                        connectingCandidate = null
                        rtcConfig = nextRtcConfig
                        network = target
                        chosenInstanceName = if (usedUrl == target.url) "" else usedInstanceName.ifBlank { instanceFor(target).second }
                        saveInstance(target, usedUrl, chosenInstanceName)
                        // Запоминаем фактическую рабочую сеть только после успешной
                        // проверки: раньше преф писался до пробы, и прерванный
                        // переход оставлял после себя чужую сеть на следующий запуск.
                        prefs.edit().putString("network", target.name).apply()
                        connection = ready
                        if (afterConnect != null) {
                            // Транспорт поднят: дальше решает страница выбора инстанса,
                            // в аккаунт автоматически не входим.
                            afterConnect(target, usedUrl, chosenInstanceName)
                        } else if (previousIdentity == null) login() else enter(previousIdentity)
                    }
                }
            } catch (error: Exception) {
                live?.close()
                if (connectingCandidate === live) connectingCandidate = null
                runOnUiThread {
                    if (serial == attempt && !isDestroyed) {
                        val actions = mutableListOf<Pair<String, () -> Unit>>(
                            L10n.t(R.string.belka_str_031) to { connect(next, instanceUrl, instanceName) },
                            L10n.t(R.string.belka_str_032) to { choose() },
                        )
                        if (next == Network.YGG) {
                            actions.add(L10n.t(R.string.belka_str_033) to { show(Page.InstancePick(Network.YGG)) })
                        }
                        center(L10n.t(R.string.belka_str_034), error.message ?: "", *actions.toTypedArray())
                    }
                }
            }
        }
    }

    /**
     * Если Ygg-нода умерла в фоне тихо (сокеты лежат, HTTP висит),
     * перезапускаем её с ротацией пиров: раз в 30 секунд лёгкая проба
     * /stats, два провала подряд — рестарт ноды.
     */
    internal fun startYggWatchdog() {
        if (yggWatchdogStarted) return
        yggWatchdogStarted = true
        yggWatchdogThread = kotlin.concurrent.thread(name = "belka-ygg-watchdog", isDaemon = true) {
            var failures = 0
            while (!isDestroyed) {
                try { Thread.sleep(60_000) } catch (_: InterruptedException) { break }
                if (calls?.connected == true) { failures = 0; continue }
                val api = connection ?: continue
                if (api.network != Network.YGG) { failures = 0; continue }
                if (api.probe()) {
                    failures = 0
                    yggWatchdogAttempt = 0
                    continue
                }
                failures += 1
                // Во время активного звонка ноду не трогаем: переподключением
                // там заведует Calls со своим графиком рестартов.
                if (calls?.place != null) { failures = 0; continue }
                if (failures >= 3) {
                    failures = 0
                    yggWatchdogAttempt += 1
                    api.restartYgg(yggWatchdogAttempt)
                }
            }
        }
    }

    internal fun pins(network: Network, baseUrl: String = network.url): android.content.SharedPreferences {
        val suffix = if (baseUrl.trimEnd('/') == network.url.trimEnd('/')) "" else "-${instanceKey(baseUrl)}"
        return getSharedPreferences("pins-${network.name}$suffix", MODE_PRIVATE)
    }

    internal fun restore(api: Connection): Identity? {
        val saved = SavedSession(this, api.network, api.baseUrl)
        return try {
            val data = saved.read() ?: return null
            api.restoreCookies(data.getJSONArray("cookies"))
            val session = Identity.restore(data.getJSONObject("identity"), pins(api.network, api.baseUrl))
            val account = api.get("/me") as JSONObject
            require(session.id == account.getLong("id") && session.username == account.getString("username"))
            session
        } catch (_: Exception) {
            api.clearCookies()
            null
        }
    }

    internal fun enter(user: Identity) {
        val api = connection ?: return
        identity = user
        calls = Calls(this, api, user, ::event, ::handleVideoFrame, rtcConfig).also { client ->
            client.prepareMicrophone(hasMic())
            client.connect()
        }
        history.clear()
        show(Page.Directory(L10n.t(R.string.belka_str_040)))
        pendingRestorePage?.let { restored -> pendingRestorePage = null; show(restored) }
        if (pendingChatOpen > 0) {
            val id = pendingChatOpen
            pendingChatOpen = -1
            request({ it.post("/conversations/$id/read", JSONObject()); Unit }) {}
            request({ (it.get("/conversations") as JSONArray).objects() }) { rows ->
                rows.firstOrNull { it.getLong("id") == id }?.let { row ->
                    show(Page.Chat(VoicePlace(id, row.optString("name"), row.getString("kind"))), true)
                }
            }
        }
        // Разрешение на уведомления — один раз при входе, а не поверх звонка при ответе.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
        }
        startYggWatchdog()
        // Тихая проверка обновления при входе: диалог — только если есть новая
        // версия и пользователь не откладывал именно её.
        checkForUpdate(false)
        request({ (it.get("/me") as JSONObject) }) {
            isAdmin = it.optBoolean("is_admin")
            totpEnabled = it.optBoolean("totp_enabled")
            myDisplayName = it.optString("display_name").ifBlank { it.optString("username") }
            if (page == Page.Settings) show(Page.Settings)
        }
    }

    internal fun awaitYgg(candidate: Connection, attemptId: Long) {
        // Ноде нужно время на схождение маршрутов до сервера. Раньше рестарт
        // каждые ~9 секунд вечно обнулял конвергенцию: в логе ноды шли циклы
        // «несколько пиров подключились -> Stopping...» без единого доходимого
        // маршрута до сервера. Теперь первый рестарт — только после 45 секунд
        // непрерывных провалов, интервал рестартов растёт в полтора раза,
        // общий бюджет — три минуты.
        val until = android.os.SystemClock.elapsedRealtime() + 180_000
        var last: Exception = IllegalStateException(L10n.t(R.string.belka_str_041))
        var cycleStart = android.os.SystemClock.elapsedRealtime()
        var restartInterval = 45_000L
        var attempt = 0
        while (true) {
            checkConnect(attemptId)
            val probeOk = candidate.probe()
            checkConnect(attemptId)
            if (probeOk) return
            last = IllegalStateException(
                candidate.lastProbeError?.let { L10n.t(R.string.belka_fmt_040, it) } ?: L10n.t(R.string.belka_str_041),
            )
            val now = android.os.SystemClock.elapsedRealtime()
            if (now >= until) throw last
            if (now - cycleStart >= restartInterval) {
                cycleStart = now
                restartInterval = (restartInterval * 3 / 2).coerceAtMost(120_000)
                attempt += 1
                candidate.restartYgg(attempt)
                val number = attempt
                runOnUiThread {
                    if (!isDestroyed && serial == attemptId) center(L10n.t(R.string.belka_str_029), L10n.t(R.string.belka_fmt_041, number))
                }
            }
            Thread.sleep(400)
        }
    }

    internal fun choose() {
        center(
            "Belka",
            L10n.t(R.string.belka_str_054) +
                L10n.t(R.string.belka_str_055) +
                L10n.t(R.string.belka_str_056) +
                L10n.t(R.string.belka_str_057),
            L10n.t(R.string.belka_str_058) to { connectTransport(Network.CLEAR) },
            "Yggdrasil" to { connectTransport(Network.YGG) },
        )
    }

    internal fun login() {
        page = Page.Login
        val content = card()
        val name = input(L10n.t(R.string.belka_str_059))
        val password = input(L10n.t(R.string.belka_str_060), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val totp = input(L10n.t(R.string.belka_str_061), InputType.TYPE_CLASS_NUMBER).apply { visibility = View.GONE }
        val bootstrap = input(L10n.t(R.string.belka_bootstrap_code), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            .apply { visibility = View.GONE }
        val status = text("", 14, BelkaStyle.danger).apply { visibility = View.GONE }
        brand(content, "Belka", L10n.t(R.string.belka_str_063))
        content.addView(sectionLabel(L10n.t(R.string.belka_fmt_006, (connection?.network ?: network).label) + chosenInstanceName.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()))
        name.setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        listOf(name, password, totp, bootstrap).forEach(content::addView)
        val enter = button(L10n.t(R.string.belka_str_064), primary = true) {}
        val register = button(L10n.t(R.string.belka_str_065)) {}
        fun submit(create: Boolean) {
            val username = name.text.toString().trim()
            val pass = password.text.toString()
            val code = totp.text.toString().trim()
            val bootstrapCode = bootstrap.text.toString().trim()
            bootstrap.text.clear()
            status.visibility = View.VISIBLE
            status.setTextColor(BelkaStyle.danger)
            if (username.isBlank() || pass.isBlank()) { status.text = L10n.t(R.string.belka_str_066); return }
            enter.isEnabled = false
            register.isEnabled = false
            status.setTextColor(BelkaStyle.muted)
            status.text = L10n.t(R.string.belka_str_067)
            request({ api ->
                val credentials = Identity.credentials(username, pass, create)
                if (create && bootstrapCode.isNotBlank()) credentials.put("bootstrap_code", bootstrapCode)
                if (!create && code.isNotBlank()) credentials.put("totp_code", code)
                val account = api.post(if (create) "/register" else "/login", credentials) as JSONObject
                val person = Identity.open(account, pass, pins(api.network, api.baseUrl))
                runCatching { SavedSession(this, api.network, api.baseUrl).write(
                    obj("identity" to person.persist(), "cookies" to api.cookiesForStorage())) }
                person
            }, onError = { error ->
                enter.isEnabled = true
                register.isEnabled = true
                if ((error as? RequestFailure)?.status == 428) { totp.visibility = View.VISIBLE; totp.requestFocus() }
                val bootstrapRequired = create && (error as? RequestFailure)?.status == 403 &&
                    (error.message.orEmpty().startsWith("bootstrap_required:") ||
                        error.message.orEmpty().contains("код первого администратора"))
                if (bootstrapRequired) {
                    bootstrap.visibility = View.VISIBLE
                    bootstrap.requestFocus()
                }
                status.setTextColor(BelkaStyle.danger)
                status.text = if (bootstrapRequired) L10n.t(R.string.belka_bootstrap_code) else error.message
            }, done = ::enter)
        }
        enter.setOnClickListener { submit(false) }
        register.setOnClickListener { submit(true) }
        fullWidth(content, enter)
        fullWidth(content, register)
        content.addView(status)
        fullWidth(content, button(L10n.t(R.string.belka_str_back_instances), icon = BelkaIcon.SETTINGS) {
            show(Page.InstancePick(network))
        })
        frame(authScreen(content))
    }

    internal fun <T> request(block: (Connection) -> T, onError: (Exception) -> Unit = { toast(it.message) }, done: (T) -> Unit) {
        val api = connection
        if (api == null) {
            runOnUiThread { onError(RequestFailure(0, L10n.t(R.string.belka_str_005))) }
            return
        }
        netWorker.execute {
            // Раньше оба колбэка молча терялись, если во время запроса сеть
            // переподключилась: флаг загрузки чата оставался true навсегда.
            val lost = RequestFailure(0, L10n.t(R.string.belka_str_005))
            try {
                val value = block(api)
                val active = connection === api && !isDestroyed
                runOnUiThread { if (active) done(value) else onError(lost) }
            } catch (error: Exception) {
                val active = connection === api && !isDestroyed
                runOnUiThread { if (active) onError(error) else onError(lost) }
            }
        }
    }

    internal fun show(next: Page, remember: Boolean = false) {
        val oldChat = (page as? Page.Chat)?.place?.id
        val newChat = (next as? Page.Chat)?.place?.id
        if (oldChat != newChat) {
            replyTarget = null
            ++attachmentRevision
        }
        if (remember && page != next) history.addLast(page)
        page = next
        messageAdapter = null
        messageView = null
        settingsScroll = null
        peopleList = null
        micButton = null
        earsButton = null
        cameraButton = null
        screenButton = null
        speakerButton = null
        callLabel = null
        when (next) {
            Page.Login -> login()
            Page.Call -> callPage()
            is Page.InstancePick -> instancePickPage(next.network)
            Page.Settings -> settingsPage()
            is Page.Directory -> directory(next)
            is Page.Server -> server(next)
            is Page.Members -> membersPage(next)
            is Page.Chat -> chat(next)
        }
    }

    @Deprecated("Handled by Android’s gesture callback on current versions")
    override fun onBackPressed() = goBack()

    internal fun goBack() {
        if (history.isNotEmpty()) { show(history.removeLast()); return }
        if (identity != null && page != Page.Directory(L10n.t(R.string.belka_str_040))) show(Page.Directory(L10n.t(R.string.belka_str_040)))
        else moveTaskToBack(true)
    }

    internal fun sortedChatRows(): List<JSONObject> = cachedChatRows.sortedByDescending {
        conversationActivity[it.getLong("id")] ?: it.optLong("updated_at", 0L)
    }

    internal fun chatRows(rows: List<JSONObject>): List<DirectoryRow> = rows.map { item ->
        val participants = item.optJSONArray("participants")
        val names = if (participants == null) "" else
            (0 until participants.length()).mapNotNull { i ->
                participants.optString(i).takeIf(String::isNotBlank)
            }.joinToString(" · ")
        DirectoryRow(
            item.optString("name", L10n.t(R.string.belka_str_004)),
            when (item.optString("kind")) {
                "dm" -> L10n.t(R.string.belka_str_075)
                "group" -> L10n.t(R.string.belka_str_076) + if (names.isNotBlank()) "\n$names" else ""
                else -> L10n.t(R.string.belka_str_077)
            },
            BelkaIcon.CHAT,
            avatar = item.optString("avatar_emoji"),
            unread = item.optInt("unread"),
        )
    }

    internal fun friendRows(friends: List<JSONObject>): List<DirectoryRow> = friends.map { friend ->
        DirectoryRow(
            friend.optString("display_name").ifBlank { friend.optString("username") },
            when {
                !friend.optBoolean("online") -> L10n.t(R.string.belka_str_092)
                friend.optString("presence_status") == "dnd" -> L10n.t(R.string.belka_str_presence_dnd)
                else -> L10n.t(R.string.belka_str_091)
            },
            BelkaIcon.FRIENDS, friend.optString("avatar_emoji"),
        )
    }

    internal fun refreshChatList() {
        val list = chatListView ?: return
        val tap = chatListOnTap ?: return
        val current = page
        if (current !is Page.Directory || current.type != L10n.t(R.string.belka_str_040)) return
        val pos = list.firstVisiblePosition
        val off = list.getChildAt(0)?.top ?: 0
        rows(list, chatRows(sortedChatRows()), L10n.t(R.string.belka_str_078), tap)
        list.setSelectionFromTop(pos, off)
    }

    internal fun directory(active: Page.Directory) {
        val content = vertical()
        header(content, "Belka", subtitle = myDisplayName.ifBlank { identity?.username.orEmpty() }).addView(networkChip())
        val tools = vertical().apply { setPadding(dp(16), dp(12), dp(16), dp(6)) }
        tools.addView(text(active.type, 27, bold = true))
        content.addView(tools)
        val list = list(content, L10n.t(R.string.belka_str_070))
        val menu = navigation(active.type)
        content.addView(menu)
        when (active.type) {
            L10n.t(R.string.belka_str_040) -> {
                tools.addView(button(L10n.t(R.string.belka_str_071), icon = BelkaIcon.ADD) { prompt(L10n.t(R.string.belka_str_072), ::startDm) })
                roomInvitesWidget(tools)
                tools.addView(button(L10n.t(R.string.belka_str_073), icon = BelkaIcon.FRIENDS) {
                    prompt(L10n.t(R.string.belka_str_074)) { name ->
                        request({ it.post("/rooms", obj("name" to name)) as JSONObject }) { room ->
                            show(Page.Chat(VoicePlace(room.getLong("id"), room.optString("name", name), "group")), true)
                        }
                    }
                })
                request({ (it.get("/conversations") as JSONArray).objects() }) { loaded ->
                    if (page == active) {
                        cachedChatRows = loaded
                        chatListView = list
                        val tap: (Int) -> Unit = { index ->
                            sortedChatRows().getOrNull(index)?.let { row ->
                                request({ api -> api.post("/conversations/${row.getLong("id")}/read", JSONObject()); Unit }) {
                                    row.put("unread", 0)
                                    refreshChatList()
                                }
                                show(Page.Chat(VoicePlace(row.getLong("id"), row.optString("name", L10n.t(R.string.belka_str_004)), row.getString("kind"))), true)
                            }
                        }
                        chatListOnTap = tap
                        rows(list, chatRows(sortedChatRows()), L10n.t(R.string.belka_str_078), tap)
                    }
                    list.setOnItemLongClickListener { _, _, index, _ ->
                        val row = sortedChatRows().getOrNull(index) ?: return@setOnItemLongClickListener true
                        confirmDialog(L10n.t(R.string.belka_str_079), L10n.t(R.string.belka_fmt_900, row.optString("name", L10n.t(R.string.belka_str_004)))) {
                            request({ it.delete("/conversations/${row.getLong("id")}") }) {
                                toast(L10n.t(R.string.belka_str_081))
                                show(active)
                            }
                        }
                        true
                    }
                }
            }
            L10n.t(R.string.belka_str_082) -> {
                tools.addView(button(L10n.t(R.string.belka_str_083), icon = BelkaIcon.ADD) { prompt(L10n.t(R.string.belka_str_084)) { username ->
                    request({ it.post("/friends/requests", obj("username" to username)) }) { toast(L10n.t(R.string.belka_str_085)) }
                } })
                friendRequestsWidget(tools)
                val searchRow = horizontal().apply { setPadding(0, dp(8), 0, 0) }
                val query = input(L10n.t(R.string.belka_str_087))
                searchRow.addView(query, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
                tools.addView(searchRow)
                var searchGeneration = 0
                var searchTask: Runnable? = null
                val showFriends: (List<JSONObject>) -> Unit = { friends ->
                    cachedFriends = friends
                    if (page == active) rows(list, friendRows(friends), L10n.t(R.string.belka_str_093)) {
                        openProfile(friends[it].getLong("id"), null, friends[it].optBoolean("online"), "friend")
                    }
                }
                query.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        searchTask?.let(mainHandler::removeCallbacks)
                        val generation = ++searchGeneration
                        val term = s?.toString()?.trim().orEmpty()
                        if (term.isBlank()) {
                            // Пустой поиск не дёргает сеть второй раз — показываем кэш.
                            if (cachedFriends.isNotEmpty()) showFriends(cachedFriends)
                            else request({ (it.get("/friends") as JSONArray).objects() }, done = showFriends)
                            return
                        }
                        searchTask = Runnable {
                            val encoded = URLEncoder.encode(term, "UTF-8")
                            request({ (it.get("/users?query=$encoded") as JSONArray).objects() }) { users ->
                                if (page == active && generation == searchGeneration) rows(list, users.map {
                                    DirectoryRow(it.optString("display_name").ifBlank { it.optString("username") }, L10n.t(R.string.belka_str_089), BelkaIcon.FRIENDS, it.optString("avatar_emoji"))
                                }, L10n.t(R.string.belka_str_090)) { openProfile(users[it].getLong("id"), null, null, "search") }
                            }
                        }
                        mainHandler.postDelayed(searchTask!!, 220)
                    }
                    override fun afterTextChanged(s: android.text.Editable?) = Unit
                })
                if (cachedFriends.isNotEmpty()) showFriends(cachedFriends)
                request({ (it.get("/friends") as JSONArray).objects() }, done = showFriends)
            }
            L10n.t(R.string.belka_str_094) -> {
                tools.addView(button(L10n.t(R.string.belka_str_095), icon = BelkaIcon.ADD) { prompt(L10n.t(R.string.belka_str_096)) { name ->
                    request({ it.post("/servers", obj("name" to name)) as JSONObject }) {
                        show(Page.Server(it.getLong("id"), it.getString("name")), true)
                    }
                } })
                tools.addView(button(L10n.t(R.string.belka_str_097), icon = BelkaIcon.NEXT) { prompt(L10n.t(R.string.belka_str_098), ::joinByCode) })
                tools.addView(button(L10n.t(R.string.belka_str_099), icon = BelkaIcon.SERVERS, action = ::publicServersDialog))
                request({ (it.get("/servers") as JSONArray).objects() }) { servers ->
                    if (page == active) rows(list, servers.map {
                        DirectoryRow(it.getString("name"), L10n.t(R.string.belka_str_100), BelkaIcon.SERVERS)
                    }, L10n.t(R.string.belka_str_101)) {
                        show(Page.Server(servers[it].getLong("id"), servers[it].getString("name")), true)
                    }
                }
            }
        }
        frame(content, menu, list)
    }

    internal fun server(active: Page.Server) {
        val content = vertical()
        header(content, active.name, true, L10n.t(R.string.belka_str_102))
        val tools = vertical().apply { setPadding(dp(16), dp(10), dp(16), 0) }
        content.addView(tools)
        val list = list(content, L10n.t(R.string.belka_str_103))
        frame(content, returnSpace = list)
        request({ api ->
            val channels = (api.get("/servers/${active.id}/channels") as JSONArray).objects()
            val members = (api.get("/servers/${active.id}/members") as JSONArray).objects()
            val roles = (api.get("/servers/${active.id}/roles") as JSONArray).objects()
            val mine = (api.get("/servers") as JSONArray).objects().firstOrNull { it.optLong("id") == active.id }
            Triple(channels, members, Triple(
                roles,
                mine?.optJSONObject("permissions") ?: JSONObject(),
                mine?.optLong("owner_id") ?: 0L,
            ))
        }) { result ->
            if (page != active) return@request
            val channels = result.first
            val members = result.second
            val roles = result.third.first
            val perms = result.third.second
            val ownerId = result.third.third
            val myRank = members.firstOrNull { it.optLong("user_id") == identity?.id }?.optInt("rank") ?: 0

            tools.addView(button(L10n.t(R.string.belka_str_104), icon = BelkaIcon.FRIENDS) { show(Page.Members(active.id, active.name), true) })
            tools.addView(button(L10n.t(R.string.belka_str_105), icon = BelkaIcon.SETTINGS) { rolesDialog(active, roles, perms, myRank) })
            if (perms.optBoolean("invite")) tools.addView(button(L10n.t(R.string.belka_str_106), icon = BelkaIcon.ADD) { createInvite(active) })
            if (perms.optBoolean("manage_channels")) tools.addView(button(L10n.t(R.string.belka_str_107), icon = BelkaIcon.HASH) {
                createChannelPrompt(active) { show(active) }
            })
            if (perms.optBoolean("manage_server")) {
                tools.addView(button(L10n.t(R.string.belka_str_108), icon = BelkaIcon.SETTINGS) {
                    prompt(L10n.t(R.string.belka_str_109)) { name ->
                        request({ it.post("/servers/${active.id}", obj("name" to name)) }) {
                            show(Page.Server(active.id, name)); toast(L10n.t(R.string.belka_str_110))
                        }
                    }
                })
                tools.addView(button(L10n.t(R.string.belka_str_111)) {
                    confirmDialog(L10n.t(R.string.belka_str_112), L10n.t(R.string.belka_fmt_007, active.name)) {
                        request({ it.delete("/servers/${active.id}") }) {
                            toast(L10n.t(R.string.belka_str_113)); show(Page.Directory(L10n.t(R.string.belka_str_094)))
                        }
                    }
                }.apply { styleDangerButton(this) })
            }
            if (ownerId != identity?.id) {
                tools.addView(button(L10n.t(R.string.belka_str_leave_server)) {
                    confirmDialog(
                        L10n.t(R.string.belka_str_leave_server),
                        L10n.t(R.string.belka_fmt_leave_server, active.name),
                    ) {
                        request({ it.post("/servers/${active.id}/leave", JSONObject()); Unit }) {
                            toast(L10n.t(R.string.belka_str_left_server))
                            show(Page.Directory(L10n.t(R.string.belka_str_094)), true)
                        }
                    }
                }.apply { styleDangerButton(this) })
            }

            rows(list, channels.map {
                val voice = it.getString("kind") == "voice"
                val inVoice = it.optJSONArray("voice_members")?.length() ?: 0
                DirectoryRow(
                    it.getString("name"),
                    if (voice) L10n.t(R.string.belka_str_114) + if (inVoice > 0) L10n.t(R.string.belka_fmt_042, inVoice) else "" else L10n.t(R.string.belka_str_077),
                    if (voice) BelkaIcon.SOUND else BelkaIcon.HASH,
                )
            }, L10n.t(R.string.belka_str_115)) { index ->
                val row = channels[index]
                val target = VoicePlace(row.getLong("id"), row.getString("name"), row.getString("kind"), active.id)
                if (target.kind == "voice") {
                    calls?.join(target, hasMic())
                    if (calls?.place?.id == target.id) {
                        show(Page.Call, true)
                        if (!hasMic()) askMic()
                    }
                } else show(Page.Chat(target), true)
            }
            list.setOnItemLongClickListener { _, _, index, _ ->
                if (!perms.optBoolean("manage_channels") && !perms.optBoolean("manage_server")) return@setOnItemLongClickListener false
                val channel = channels[index]
                confirmDialog(L10n.t(R.string.belka_str_116), L10n.t(R.string.belka_fmt_901, channel.optString("name"))) {
                    request({ it.delete("/servers/${active.id}/channels/${channel.getLong("id")}") }) { show(active) }
                }
                true
            }
        }
    }

    internal fun membersPage(active: Page.Members) {
        val content = vertical()
        header(content, active.name, true, L10n.t(R.string.belka_str_118))
        val list = list(content, L10n.t(R.string.belka_str_119))
        frame(content, returnSpace = list)
        request({ (it.get("/servers/${active.id}/members") as JSONArray).objects() }) { members ->
            if (page == active) rows(list, members.map { member ->
                val roleName = member.optString("role_name").ifBlank { member.optString("role") }
                DirectoryRow(
                    member.optString("username"),
                    "$roleName · ${when {
                        !member.optBoolean("online") -> L10n.t(R.string.belka_str_092)
                        member.optString("presence_status") == "dnd" -> L10n.t(R.string.belka_str_presence_dnd)
                        else -> L10n.t(R.string.belka_str_091)
                    }}",
                    BelkaIcon.FRIENDS, member.optString("avatar_emoji"), roleColorOf(member),
                )
            }, L10n.t(R.string.belka_str_120)) { index ->
                val member = members[index]
                openProfile(member.getLong("user_id"), active.id, member.optBoolean("online"), null)
            }
        }
    }

    internal fun createInvite(server: Page.Server) {
        request({ it.post("/servers/${server.id}/invite", obj("max_uses" to 0, "expires_hours" to 0)) as JSONObject }) { invite ->
            val code = invite.optString("code")
            val link = "${network.url.trimEnd('/')}/?invite=$code"
            alertBuilder().setTitle(L10n.t(R.string.belka_fmt_008, server.name))
                .setMessage(link)
                .setPositiveButton(L10n.t(R.string.belka_str_copy)) { _, _ ->
                    val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Belka invite", link))
                    toast(L10n.t(R.string.belka_str_copied))
                }
                .setNegativeButton(L10n.t(R.string.belka_str_121), null).showThemed()
        }
    }

    internal fun createChannelPrompt(server: Page.Server, done: () -> Unit) {
        val field = input(L10n.t(R.string.belka_str_122))
        val body = vertical().apply { setPadding(dp(18), dp(8), dp(18), dp(8)); addView(field) }
        val dialog = alertBuilder().setTitle(L10n.t(R.string.belka_str_123)).setView(body)
            .setNegativeButton(L10n.t(R.string.belka_str_051), null)
            .setPositiveButton(L10n.t(R.string.belka_str_124), null)
            .setNeutralButton(L10n.t(R.string.belka_str_125), null).showThemed()
        fun create(kind: String) {
            val name = field.text.toString().trim()
            if (name.isBlank()) { field.error = L10n.t(R.string.belka_str_126); return }
            dialog.dismiss()
            request({ it.post("/servers/${server.id}/channels", obj("name" to name, "kind" to kind)) }) {
                toast(L10n.t(R.string.belka_str_127)); done()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { create("text") }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { create("voice") }
    }

    internal fun rolesDialog(server: Page.Server, roles: List<JSONObject>, perms: JSONObject, myRank: Int) {
        val canEdit = perms.optBoolean("manage_roles") && myRank > 0
        val items = roles.map { role ->
            role.optString("name") +
                if (role.optInt("rank") >= 1000) L10n.t(R.string.belka_str_128) else ""
        }.toTypedArray()
        val builder = alertBuilder().setTitle(L10n.t(R.string.belka_fmt_010, server.name)).setItems(items) { dialog, index ->
            val role = roles[index]
            if (canEdit && role.optInt("rank") < 1000 && role.optInt("rank") < myRank) {
                editRoleDialog(server, role) { show(server) }
            } else {
                val granted = role.optJSONObject("permissions")?.let { p ->
                    permissionDefs().filter { p.optBoolean(it.first) }.joinToString { it.second }
                }.orEmpty().ifBlank { L10n.t(R.string.belka_str_130) }
                alertBuilder().setTitle(role.optString("name")).setMessage(L10n.t(R.string.belka_fmt_043, granted))
                    .setPositiveButton(L10n.t(R.string.belka_str_121), null).showThemed()
            }
            dialog.dismiss()
        }.setNegativeButton(L10n.t(R.string.belka_str_121), null)
        if (canEdit) builder.setNeutralButton(L10n.t(R.string.belka_str_131)) { _, _ -> editRoleDialog(server, null) { show(server) } }
        builder.showThemed()
    }

    internal fun editRoleDialog(server: Page.Server, role: JSONObject?, done: () -> Unit) {
        val content = vertical().apply { setPadding(dp(18), dp(12), dp(18), dp(12)) }
        content.addView(sectionLabel(L10n.t(R.string.belka_str_132)))
        val name = input(L10n.t(R.string.belka_str_133)).apply { setText(role?.optString("name") ?: ""); setSingleLine() }
        content.addView(name)
        content.addView(sectionLabel(L10n.t(R.string.belka_str_134)).apply { setPadding(0, dp(8), 0, dp(4)) })
        val color = input(L10n.t(R.string.belka_str_135)).apply { setText(role?.optString("color") ?: ""); setSingleLine() }
        content.addView(color)
        val swatches = horizontal()
        listOf("", "#A8A29E", "#f0b232", "#e67e22", "#e74c3c", "#2ecc71", "#3498db", "#9b59b6", "#e91e63").forEach { hex ->
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (hex.isEmpty()) BelkaStyle.raised else parseColor(hex) ?: BelkaStyle.raised)
                    setStroke(dp(1), BelkaStyle.outline)
                }
                contentDescription = hex.ifBlank { L10n.t(R.string.belka_str_136) }
                isFocusable = true
                setOnClickListener { color.setText(hex) }
            }
            swatches.addView(dot, LinearLayout.LayoutParams(dp(34), dp(34)).apply { setMargins(dp(3), dp(2), dp(3), dp(2)) })
        }
        content.addView(swatches)
        content.addView(text(L10n.t(R.string.belka_str_role_color_hint), 11, BelkaStyle.muted))
        content.addView(sectionLabel(L10n.t(R.string.belka_str_role_rank)).apply { setPadding(0, dp(8), 0, dp(4)) })
        val rank = input(L10n.t(R.string.belka_str_role_rank_hint)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(((role?.optInt("rank")?.takeIf { it in 0..99 } ?: 1)).toString())
            setSingleLine()
        }
        content.addView(rank)
        content.addView(sectionLabel(L10n.t(R.string.belka_str_138)).apply { setPadding(0, dp(8), 0, dp(4)) })
        val boxes = linkedMapOf<String, CheckBox>()
        val existing = role?.optJSONObject("permissions") ?: JSONObject()
        for ((key, label) in permissionDefs()) {
            val box = belkaCheckBox(label, existing.optBoolean(key))
            boxes[key] = box
            content.addView(box)
        }
        if (role != null) fullWidth(content, button(L10n.t(R.string.belka_str_139)) {
            confirmDialog(L10n.t(R.string.belka_str_140), L10n.t(R.string.belka_fmt_011, role.optString("name"))) {
                request({ it.delete("/servers/${server.id}/roles/${role.getLong("id")}") }) {
                    toast(L10n.t(R.string.belka_str_142)); done()
                }
            }
        }.apply { styleDangerButton(this) })

        val dialog = alertBuilder()
            .setTitle(role?.let { L10n.t(R.string.belka_fmt_012, it.optString("name")) } ?: L10n.t(R.string.belka_str_131))
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(L10n.t(R.string.belka_str_051), null).setPositiveButton(L10n.t(R.string.belka_str_143), null).showThemed()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val roleName = name.text.toString().trim()
            if (roleName.isBlank()) { name.error = L10n.t(R.string.belka_str_126); return@setOnClickListener }
            val permissions = JSONObject()
            for ((key, box) in boxes) permissions.put(key, box.isChecked)
            val rankValue = rank.text.toString().toIntOrNull()?.coerceIn(0, 99) ?: 1
            val body = obj(
                "name" to roleName,
                "color" to color.text.toString().trim(),
                "rank" to rankValue,
                "permissions" to permissions,
            )
            request({
                if (role == null) it.post("/servers/${server.id}/roles", body)
                else it.post("/servers/${server.id}/roles/${role.getLong("id")}", body)
            }, onError = { toast(it.message) }) {
                dialog.dismiss(); toast(L10n.t(R.string.belka_str_144)); done()
            }
        }
    }

    internal fun startDm(name: String) {
        request({ it.post("/dm", obj("username" to name)) as JSONObject }) { room ->
            show(Page.Chat(VoicePlace(room.getLong("id"), room.optString("name", name), "dm")), true)
        }
    }

    internal fun joinByCode(text: String) {
        val code = text.trim().substringAfter("invite=", text.trim()).substringBefore('&').substringAfterLast('/')
        if (code.isBlank()) { toast(L10n.t(R.string.belka_str_145)); return }
        request({ it.post("/invites/${URLEncoder.encode(code, "UTF-8")}/join") as JSONObject }) { server ->
            toast(L10n.t(R.string.belka_str_146))
            show(Page.Server(server.getLong("id"), server.getString("name")), true)
        }
    }

    internal fun publicServersDialog() {
        request({ (it.get("/public-servers") as JSONArray).objects() }) { servers ->
            if (servers.isEmpty()) { toast(L10n.t(R.string.belka_str_101)); return@request }
            alertBuilder().setTitle(L10n.t(R.string.belka_str_147))
                .setItems(servers.map {
                    L10n.t(R.string.belka_fmt_902, it.optString("name"), it.optString("owner_name"), it.optInt("member_count")) +
                        if (it.optBoolean("joined")) L10n.t(R.string.belka_str_149) else ""
                }.toTypedArray()) { dialog, index ->
                    val server = servers[index]
                    if (server.optLong("owner_id") == identity?.id || isAdmin) {
                        dialog.dismiss()
                        confirmDialog(L10n.t(R.string.belka_str_delete_server), L10n.t(R.string.belka_fmt_server_delete, server.optString("name"))) {
                            request({ it.delete("/servers/${server.getLong("id")}") }) {
                                toast(L10n.t(R.string.belka_str_113))
                                publicServersDialog()
                            }
                        }
                    } else if (server.optBoolean("joined")) {
                        dialog.dismiss()
                        show(Page.Server(server.getLong("id"), server.getString("name")), true)
                    } else {
                        request({ it.post("/public-servers/${server.getLong("id")}/join") }) {
                            dialog.dismiss(); toast(L10n.t(R.string.belka_str_146)); show(Page.Directory(L10n.t(R.string.belka_str_094)))
                        }
                    }
                }.setNegativeButton(L10n.t(R.string.belka_str_121), null).showThemed()
        }
    }

    // У ника никаких значков нет: награды видны только плашками внутри
    // всплывающего профиля. Здесь остаётся просто имя.
    internal fun userLabel(user: JSONObject): String =
        user.optString("display_name").ifBlank { user.optString("username") }

    internal fun parseColor(value: String?): Int? =
        value?.takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }?.let { runCatching { Color.parseColor(it) }.getOrNull() }

    internal fun roleColorOf(user: JSONObject): Int =
        parseColor(user.optString("role_color")) ?: parseColor(user.optJSONObject("role")?.optString("color")) ?: BelkaStyle.ink

    internal fun badgePill(icon: String, label: String): View = text("$icon $label", 11, accent, bold = true).apply {
        letterSpacing = .06f
        background = shape(BelkaStyle.mix(BelkaStyle.surface, accent, .18f), BelkaStyle.RADIUS, accent)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6); bottomMargin = dp(6) }
    }

    internal fun profileField(container: LinearLayout, title: String, value: String, valueColor: Int = BelkaStyle.ink) {
        container.addView(sectionLabel(title).apply { setPadding(0, dp(10), 0, dp(4)) })
        container.addView(text(value, 14, valueColor))
    }

    // Всплывающий профиль пользователя: ник без значков, награды —
    // отдельными плашками, поля оформлены как заголовки разделов.
    internal fun openProfile(userId: Long, serverId: Long? = null, online: Boolean? = null, relation: String? = null) {
        val me = identity ?: return
        request({ api ->
            val profile = api.get("/users/$userId/profile${serverId?.let { "?server=$it" } ?: ""}") as JSONObject
            var ctx: JSONObject? = null
            if (serverId != null) {
                val members = (api.get("/servers/$serverId/members") as JSONArray).objects()
                val roles = (api.get("/servers/$serverId/roles") as JSONArray).objects()
                val mine = (api.get("/servers") as JSONArray).objects().firstOrNull { it.optLong("id") == serverId }
                val myRow = members.firstOrNull { it.optLong("user_id") == me.id }
                val targetRow = members.firstOrNull { it.optLong("user_id") == userId }
                ctx = obj(
                    "roles" to JSONArray(roles),
                    "perms" to (mine?.optJSONObject("permissions") ?: JSONObject()),
                    "myRank" to (myRow?.optInt("rank") ?: 0),
                    "targetRank" to (targetRow?.optInt("rank") ?: 0),
                    "targetRoleText" to (targetRow?.optString("role") ?: ""),
                    "targetRoleId" to (targetRow?.optLong("role_id") ?: 0L),
                )
            }
            obj("profile" to profile, "ctx" to ctx)
        }) { result ->
            showProfile(result.getJSONObject("profile"), result.optJSONObject("ctx"), serverId, online, relation)
        }
    }

    internal fun showProfile(profile: JSONObject, ctx: JSONObject?, serverId: Long?, online: Boolean?, relation: String?) {
        val me = identity ?: return
        val userId = profile.optLong("id")
        // Номер для отображения: без дыр после удаления чужих аккаунтов.
        // Внутренний id по-прежнему используется для API и E2E-ключей.
        val accountNo = profile.optLong("account_no", userId)
        val username = profile.optString("username")
        val displayName = profile.optString("display_name").ifBlank { username }
        val isSelf = userId == me.id
        val badges = profile.optString("badge").split('+').filter(String::isNotBlank)
        val content = vertical().apply { setPadding(dp(18), dp(14), dp(18), dp(10)) }

        val head = horizontal()
        head.addView(avatar(username, profile.optString("avatar_emoji"), BelkaIcon.FRIENDS, 50))
        val roleColor = parseColor(profile.optJSONObject("role")?.optString("color"))
        head.addView(vertical().apply {
            setPadding(dp(12), 0, 0, 0)
            addView(text(displayName, 19, roleColor ?: BelkaStyle.ink, bold = true).apply { limitLine() })
            val sub = buildString {
                if (profile.has("id")) append('#').append(accountNo)
                if (online != null) append(" · ").append(if (online) L10n.t(R.string.belka_str_091) else L10n.t(R.string.belka_str_092))
            }
            if (sub.isNotBlank()) addView(text(sub, 12, BelkaStyle.muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(head)

        if (badges.isNotEmpty() || profile.optBoolean("is_admin")) {
            val row = horizontal().apply { gravity = Gravity.START; setPadding(0, dp(10), 0, dp(2)) }
            if ("artist" in badges) row.addView(badgePill("🎵", L10n.t(R.string.belka_str_150)))
            if ("sponsor" in badges) row.addView(badgePill("💱", L10n.t(R.string.belka_str_151)))
            if ("tester" in badges) row.addView(badgePill("🧪", L10n.t(R.string.belka_str_tester_badge)))
            if (profile.optBoolean("is_admin")) row.addView(badgePill("🛡️", L10n.t(R.string.belka_str_152)))
            content.addView(row)
        }

        val common = profile.optJSONArray("shared_servers")?.objects()
            ?.joinToString { it.optString("name") }.orEmpty().ifBlank { L10n.t(R.string.belka_str_153) }
        val created = profile.optLong("created_at")
        val createdText = if (created > 0) SimpleDateFormat("dd.MM.yyyy", Locale("ru", "RU")).format(Date(created * 1000)) else "—"

        var dialog: AlertDialog? = null
        fun refresh() {
            dialog?.dismiss()
            openProfile(userId, serverId, online, relation)
        }

        if (isSelf) {
            content.addView(sectionLabel(L10n.t(R.string.belka_str_154)).apply { setPadding(0, dp(12), 0, dp(4)) })
            val bio = input(L10n.t(R.string.belka_str_154)).apply {
                setText(profile.optString("bio"))
                filters = arrayOf(InputFilter.LengthFilter(100))
                maxLines = 3
            }
            content.addView(bio)
            var policy = profile.optString("dm_policy").ifBlank { "all" }
            val policyRow = horizontal()
            fun policyButton(label: String, value: String): Button = button(label, primary = policy == value) {
                policy = value
                policyRow.removeAllViews()
                policyRow.addView(policyButton(L10n.t(R.string.belka_str_155), "all"))
                policyRow.addView(policyButton(L10n.t(R.string.belka_str_156), "friends"))
            }
            policyRow.addView(policyButton(L10n.t(R.string.belka_str_155), "all"))
            policyRow.addView(policyButton(L10n.t(R.string.belka_str_156), "friends"))
            content.addView(sectionLabel(L10n.t(R.string.belka_str_157)).apply { setPadding(0, dp(8), 0, dp(4)) })
            content.addView(policyRow)
            fullWidth(content, button(L10n.t(R.string.belka_str_158), primary = true) {
                val currentPolicy = policy
                request({ it.post("/profile", obj("bio" to bio.text.toString(), "dm_policy" to currentPolicy)) }) {
                    toast(L10n.t(R.string.belka_str_159))
                    show(page)
                    dialog?.dismiss()
                }
            })
            if ("artist" !in badges) fullWidth(content, button(L10n.t(R.string.belka_str_160)) {
                prompt(L10n.t(R.string.belka_str_161)) { url -> prompt(L10n.t(R.string.belka_str_162)) { note ->
                    request({ it.post("/badge/request", obj("url" to url, "note" to note, "kind" to "artist")) }) {
                        toast(L10n.t(R.string.belka_str_163)); dialog?.dismiss()
                    }
                } }
            })
            if ("sponsor" in badges) content.addView(text(L10n.t(R.string.belka_str_164), 13, BelkaStyle.muted))
        } else {
            profileField(content, L10n.t(R.string.belka_str_154), profile.optString("bio").ifBlank { L10n.t(R.string.belka_str_165) })
            profile.optJSONObject("role")?.let {
                profileField(content, L10n.t(R.string.belka_str_166), it.optString("name"), parseColor(it.optString("color")) ?: BelkaStyle.ink)
            }
            profileField(content, L10n.t(R.string.belka_str_167), common)
            profileField(content, L10n.t(R.string.belka_str_168), createdText)
            // Кнопка ссылки артиста показывается только при статусе artist.
            if ("artist" in badges) profile.optString("badge_url").takeIf { it.startsWith("http") }?.let { url ->
                fullWidth(content, button(L10n.t(R.string.belka_str_169)) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } })
            }
            fullWidth(content, button(L10n.t(R.string.belka_str_170), primary = true) { dialog?.dismiss(); startDm(username) })
            if (relation == "friend") fullWidth(content, button(L10n.t(R.string.belka_str_171)) {
                alertBuilder().setTitle(L10n.t(R.string.belka_str_172))
                    .setMessage(L10n.t(R.string.belka_fmt_044, username))
                    .setPositiveButton(L10n.t(R.string.belka_str_173)) { _, _ ->
                        request({ it.delete("/friends/$userId") }) { dialog?.dismiss(); show(page); toast(L10n.t(R.string.belka_str_174)) }
                    }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
            })
            if (relation == "search") fullWidth(content, button(L10n.t(R.string.belka_str_175)) {
                request({ it.post("/friends/requests", obj("username" to username)) }) {
                    toast(L10n.t(R.string.belka_str_085)); dialog?.dismiss()
                }
            })
            val blockedByMe = profile.optBoolean("blocked_by_me")
            // Block is available for every other user, friend or not.
            if (!isSelf) fullWidth(content, button(L10n.t(
                if (blockedByMe) R.string.belka_str_376 else R.string.belka_str_375,
            )) {
                if (blockedByMe) {
                    confirmDialog(L10n.t(R.string.belka_str_376), username) {
                        request({ it.delete("/users/$userId/block") }) {
                            dialog?.dismiss(); show(page)
                        }
                    }
                } else {
                    confirmDialog(
                        L10n.t(R.string.belka_str_375),
                        L10n.t(R.string.belka_fmt_377, username),
                    ) {
                        request({ it.post("/users/$userId/block") }) {
                            dialog?.dismiss(); show(page)
                        }
                    }
                }
            }.apply { styleDangerButton(this) })

            if (serverId != null && ctx != null) {
                val perms = ctx.optJSONObject("perms") ?: JSONObject()
                val myRank = ctx.optInt("myRank")
                val targetRank = ctx.optInt("targetRank")
                val targetRoleText = ctx.optString("targetRoleText")
                val owner = targetRoleText == "owner"
                val canTouch = myRank == 1000 || targetRank < myRank
                if (perms.optBoolean("manage_roles") && !owner && canTouch) {
                    fullWidth(content, button(L10n.t(R.string.belka_str_176)) {
                        val rolesArray = ctx.optJSONArray("roles") ?: JSONArray()
                        val roles = (0 until rolesArray.length()).map { rolesArray.getJSONObject(it) }
                        val names = (listOf(L10n.t(R.string.belka_str_177)) + roles.map { it.optString("name") }).toTypedArray()
                        alertBuilder().setTitle(L10n.t(R.string.belka_fmt_045, username)).setItems(names) { _, index ->
                            val roleId: Long? = if (index == 0) null else roles[index - 1].optLong("id")
                            request({ it.post("/servers/$serverId/members/$userId/role", obj("role_id" to roleId)) }) {
                                toast(L10n.t(R.string.belka_str_178)); refresh()
                            }
                        }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
                    })
                }
                fun moderate(action: String, label: String, danger: Boolean) {
                    fullWidth(content, button(label, primary = !danger) {
                        alertBuilder().setTitle(label)
                            .setMessage(L10n.t(R.string.belka_fmt_046, username))
                            .setPositiveButton(L10n.t(R.string.belka_str_179)) { _, _ ->
                                request({ it.post("/servers/$serverId/members/$userId", obj("action" to action)) }) {
                                    toast(L10n.t(R.string.belka_str_180)); refresh()
                                }
                            }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
                    }.apply { if (danger) styleDangerButton(this) })
                }
                if (targetRoleText == "banned" && perms.optBoolean("ban") && canTouch) {
                    moderate("unban", L10n.t(R.string.belka_str_181), false)
                } else if (!owner && canTouch) {
                    if (perms.optBoolean("kick")) moderate("kick", L10n.t(R.string.belka_str_182), true)
                    if (perms.optBoolean("ban")) moderate("ban", L10n.t(R.string.belka_str_183), true)
                }
            }

            if (profile.optBoolean("viewer_is_admin")) {
                content.addView(sectionLabel(L10n.t(R.string.belka_str_184)).apply { setPadding(0, dp(12), 0, dp(4)) })
                if ("artist" in badges) fullWidth(content, button(L10n.t(R.string.belka_str_185)) {
                    confirmDialog(L10n.t(R.string.belka_str_186), L10n.t(R.string.belka_fmt_047, username)) {
                        request({ it.post("/admin/users/$userId/badge", obj("kind" to "artist")) }) { toast(L10n.t(R.string.belka_str_187)); refresh() }
                    }
                }.apply { styleDangerButton(this) })
                if ("sponsor" in badges) fullWidth(content, button(L10n.t(R.string.belka_str_188)) {
                    confirmDialog(L10n.t(R.string.belka_str_189), L10n.t(R.string.belka_fmt_048, username)) {
                        request({ it.post("/admin/users/$userId/badge", obj("kind" to "sponsor")) }) { toast(L10n.t(R.string.belka_str_187)); refresh() }
                    }
                }.apply { styleDangerButton(this) })
                if ("tester" in badges) fullWidth(content, button(L10n.t(R.string.belka_str_tester_revoke)) {
                    confirmDialog(L10n.t(R.string.belka_str_tester_revoke), L10n.t(R.string.belka_fmt_048, username)) {
                        request({ it.post("/admin/users/$userId/badge", obj("kind" to "tester")) }) {
                            toast(L10n.t(R.string.belka_str_tester_removed)); refresh()
                        }
                    }
                }.apply { styleDangerButton(this) })
                else fullWidth(content, button(L10n.t(R.string.belka_str_tester_grant)) {
                    request({ it.post("/admin/users/$userId/badge/grant", obj("kind" to "tester")) }) {
                        toast(L10n.t(R.string.belka_str_tester_granted)); refresh()
                    }
                })
                if (!profile.optBoolean("is_admin")) fullWidth(content, button(L10n.t(R.string.belka_str_190)) {
                    prompt(L10n.t(R.string.belka_str_191)) { typed ->
                        if (typed.trim() != L10n.t(R.string.belka_str_192)) { toast(L10n.t(R.string.belka_str_193)); return@prompt }
                        // Сервер проверяет каноничную фразу; локализованный текст
                        // нужен только для пользователя, в API уходит константа.
                        request({ it.post("/admin/users/$userId/grant-admin", obj("confirm" to "ДА_СДЕЛАТЬ_АДМИНИСТРАТОРОМ")) }) {
                            toast(L10n.t(R.string.belka_fmt_049, username)); refresh()
                        }
                    }
                })
                if (!profile.optBoolean("is_admin")) fullWidth(content, button(L10n.t(R.string.belka_str_194)) {
                    prompt(L10n.t(R.string.belka_fmt_050, username)) { typed ->
                        if (typed != username) { toast(L10n.t(R.string.belka_str_195)); return@prompt }
                        confirmDialog(L10n.t(R.string.belka_str_196), L10n.t(R.string.belka_fmt_051, username)) {
                            request({ it.delete("/admin/users/$userId") }) {
                                dialog?.dismiss(); toast(L10n.t(R.string.belka_str_197)); show(page)
                            }
                        }
                    }
                }.apply { styleDangerButton(this) })
            }
        }

        dialog = alertBuilder().setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(L10n.t(R.string.belka_str_121), null).showThemed()
        dialog.window?.setBackgroundDrawable(InsetDrawable(shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline), dp(12)))
    }

    /** Диалог поверх чата: плавающая кнопка «Вернуться в звонок» мешает
     *  нажимать пункты меню сообщения (особенно отзыв голосового). */
    internal fun AlertDialog.Builder.showOverChat(): AlertDialog {
        val previous = returnButton?.visibility ?: View.GONE
        returnButton?.visibility = View.GONE
        val dialog = create()
        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.InsetDrawable(
                shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline), dp(12),
            ),
        )
        return dialog.apply { show(); setOnDismissListener { returnButton?.visibility = previous } }
    }

    /** Все диалоги перекрашиваются под текущую тему, а не остаются коричневыми. */
    internal fun alertBuilder(): AlertDialog.Builder = AlertDialog.Builder(this)

    /** Показ диалога с фоном текущей темы (не коричневым из XML). */
    internal fun AlertDialog.Builder.showThemed(): AlertDialog = create().showThemed()

    internal fun AlertDialog.showThemed(): AlertDialog {
        window?.setBackgroundDrawable(
            android.graphics.drawable.InsetDrawable(
                shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline), dp(12),
            ),
        )
        show()
        return this
    }

    internal fun confirmDialog(title: String, message: String, action: () -> Unit) {
        val dialog = alertBuilder().setTitle(title).setMessage(message)
            .setPositiveButton(L10n.t(R.string.belka_str_179), null).setNegativeButton(L10n.t(R.string.belka_str_051), null).showOverChat()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { dialog.dismiss(); action() }
    }

    private fun requestWidget(parent: LinearLayout, title: String): LinearLayout =
        vertical().apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = shape(BelkaStyle.surface, BelkaStyle.RADIUS, BelkaStyle.outline)
            addView(text(title, 15, bold = true).apply {
                setPadding(dp(2), 0, 0, dp(8))
            })
            parent.addView(this, 0, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(6), 0, dp(6))
            })
        }

    private fun removeEmptyRequestWidget(parent: LinearLayout, widget: LinearLayout) {
        if (widget.childCount <= 1) parent.removeView(widget)
    }

    internal fun friendRequestsWidget(parent: LinearLayout) {
        val widget = requestWidget(parent, L10n.t(R.string.belka_str_199))
        request({ (it.get("/friends/requests") as JSONArray).objects() }) { invites ->
            if (invites.isEmpty()) {
                parent.removeView(widget)
                return@request
            }
            invites.forEach { invite ->
                val card = vertical().apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline)
                    val identityRow = horizontal()
                    identityRow.addView(avatar(invite.optString("display_name").ifBlank { invite.optString("username") }, invite.optString("avatar_emoji"), BelkaIcon.FRIENDS, 40))
                    identityRow.addView(text(invite.optString("display_name").ifBlank { invite.optString("username") }, 16, bold = true).apply {
                        setPadding(dp(10), dp(6), 0, 0)
                    })
                    addView(identityRow)
                    val actions = horizontal().apply { setPadding(0, dp(6), 0, 0) }
                    fun resolve(accept: Boolean) {
                        val suffix = if (accept) "accept" else "decline"
                        request({ it.post("/friends/requests/${invite.getLong("id")}/$suffix") }) {
                            widget.removeView(this)
                            removeEmptyRequestWidget(parent, widget)
                            show(page)
                        }
                    }
                    actions.addView(button(L10n.t(R.string.belka_str_200)) { resolve(true) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
                    actions.addView(button(L10n.t(R.string.belka_str_201)) { resolve(false) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
                    addView(actions)
                }
                widget.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(6)
                })
            }
        }
    }

    internal fun roomInvitesWidget(parent: LinearLayout) {
        val widget = requestWidget(parent, L10n.t(R.string.belka_str_room_invites))
        request({ (it.get("/room-invites") as JSONArray).objects() }) { invites ->
            if (invites.isEmpty()) {
                parent.removeView(widget)
                return@request
            }
            invites.forEach { invite ->
                val card = vertical().apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline)
                    addView(text(
                        L10n.t(R.string.belka_fmt_room_invite, invite.optString("inviter_name"), invite.optString("conversation_name")),
                        14, bold = true,
                    ))
                    val actions = horizontal().apply { setPadding(0, dp(6), 0, 0) }
                    fun resolve(accept: Boolean) {
                        val suffix = if (accept) "accept" else "decline"
                        request({ it.post("/room-invites/${invite.getLong("id")}/$suffix") }) {
                            widget.removeView(this)
                            removeEmptyRequestWidget(parent, widget)
                            if (accept) {
                                val roomId = invite.optLong("conversation_id")
                                show(Page.Chat(VoicePlace(roomId, invite.optString("conversation_name"), "group")), true)
                            }
                        }
                    }
                    actions.addView(button(L10n.t(R.string.belka_str_200)) { resolve(true) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
                    actions.addView(button(L10n.t(R.string.belka_str_201)) { resolve(false) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
                    addView(actions)
                }
                widget.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(6)
                })
            }
        }
    }

    internal fun chat(active: Page.Chat) {
        val content = vertical()
        val top = header(content, active.place.name, true, L10n.t(R.string.belka_str_202))
        if (active.place.kind == "group") {
            val participants = text("", 12, BelkaStyle.muted).apply {
                setPadding(dp(20), 0, dp(18), dp(6))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            content.addView(participants)
            request({ (it.get("/conversations/${active.place.id}/members") as JSONArray).objects() }) { members ->
                participants.text = members.joinToString(" · ") {
                    listOf(it.optString("avatar_emoji").trim(), userLabel(it))
                        .filter(String::isNotBlank).joinToString(" ")
                }
            }
        }
        if (active.place.kind == "group") {
            val room = active.place.id
            top.addView(iconButton(BelkaIcon.ADD, L10n.t(R.string.belka_str_203)) {
                // Сначала список друзей с аватарками, затем ручной ввод ника.
                alertBuilder()
                    .setTitle(L10n.t(R.string.belka_str_203))
                    .setItems(arrayOf(
                        L10n.t(R.string.belka_str_call_add_friend),
                        L10n.t(R.string.belka_str_204),
                    )) { _, which ->
                        if (which == 0) friendPicker(L10n.t(R.string.belka_str_203)) { friend ->
                            val name = friend.optString("username")
                            request({ it.post("/rooms/$room/members", obj("username" to name)) }) {
                                toast(L10n.t(R.string.belka_fmt_052))
                            }
                        } else prompt(L10n.t(R.string.belka_str_204)) { username ->
                            request({ it.post("/rooms/$room/members", obj("username" to username)) }) {
                                toast(L10n.t(R.string.belka_fmt_052))
                            }
                        }
                    }.showThemed()
            })
        }
        if (active.place.kind == "dm") top.addView(iconButton(
            BelkaIcon.FRIENDS, L10n.t(R.string.belka_str_378),
        ) {
            request({ (it.get("/conversations/${active.place.id}/members") as JSONArray).objects() }) { members ->
                members.firstOrNull { it.optLong("user_id") != identity?.id }?.let {
                    openProfile(it.optLong("user_id"))
                }
            }
        })
        if (active.place.kind in listOf("dm", "group")) top.addView(iconButton(BelkaIcon.PHONE, L10n.t(R.string.belka_str_205)) {
            val client = calls ?: return@iconButton
            if (client.place?.id == active.place.id) show(Page.Call, true)
            else if (client.place != null) toast(L10n.t(R.string.belka_str_206))
            else request({ (it.get("/calls") as JSONArray).objects().any { row -> row.getLong("id") == active.place.id } }) { running ->
                if (running) { client.join(active.place, hasMic(), true); show(Page.Call, true) }
                else { client.prepareMicrophone(hasMic()); client.ring(active.place) }
                if (!hasMic()) askMic()
            }
        })
        val list = list(content, L10n.t(R.string.belka_str_207)).apply {
            setStackFromBottom(true)
            transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
            selector = ColorDrawable(Color.TRANSPARENT)
        }
        val adapter = object : ArrayAdapter<ChatMessage>(this, android.R.layout.simple_list_item_1) {
            override fun isEnabled(position: Int) = false
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                ((convertView as? MessageBubble) ?: MessageBubble()).apply { bind(requireNotNull(getItem(position)), position) }
        }
        list.adapter = adapter
        list.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) = Unit
            override fun onScroll(
                view: android.widget.AbsListView?, firstVisibleItem: Int,
                visibleItemCount: Int, totalItemCount: Int,
            ) {
                if (firstVisibleItem <= 2 && hasMoreChatMessages && !loadingOlderMessages) {
                    loadOlderChat()
                }
            }
        })
        messageView = list
        messageAdapter = adapter
        hasMoreChatMessages = true
        val compose = dock().apply { gravity = Gravity.BOTTOM }
        val replyBanner = horizontal().apply {
            visibility = View.GONE
            setPadding(dp(16), dp(6), dp(12), dp(6))
            background = shape(BelkaStyle.surface, 12, BelkaStyle.outline)
        }
        val replyLabel = text("", 13, BelkaStyle.muted)
        replyBanner.addView(replyLabel, LinearLayout.LayoutParams(0, -2, 1f))
        replyBanner.addView(button("×") {
            replyTarget = null
            replyBanner.visibility = View.GONE
        })
        replyBannerView = replyLabel
        replyBannerContainer = replyBanner
        content.addView(replyBanner)
        val draft = input(L10n.t(R.string.belka_str_208), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            maxLines = 4
        }
        val composerRoom = active.place.id
        currentComposer = draft
        draft.setText(chatDrafts[composerRoom].orEmpty())
        draft.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (currentComposer === draft) chatDrafts[composerRoom] = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        compose.addView(draft, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        val attach = iconButton(BelkaIcon.PAPERCLIP, L10n.t(R.string.belka_str_209)) {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            runCatching { startActivityForResult(intent, 21) }.onFailure { toast(L10n.t(R.string.belka_str_210)) }
        }
        // Прикрепление показываем в обеих сетях: на Yggdrasil заливка идёт
        // обычным интернетом устройства мимо ноды и может не заработать —
        // тогда FileShare честно скажет, что файлообменники недоступны.
        compose.addView(attach, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        // Голосовое сообщение — только личка: сервер не принимает их в группы/каналы.
        val voiceButton = iconButton(BelkaIcon.MIC, L10n.t(R.string.belka_str_211)) { startVoiceRecord() }
        if (active.place.kind == "dm") {
            compose.addView(voiceButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        }
        val send = iconButton(BelkaIcon.SEND, L10n.t(R.string.belka_str_212), primary = true) {}
        send.setOnClickListener {
            val person = identity ?: return@setOnClickListener
            val raw = draft.text.toString()
            val value = raw.trim()
            if (value.isBlank()) return@setOnClickListener
            if (value.codePointCount(0, value.length) > network.limit) {
                toast(L10n.t(R.string.belka_fmt_014, network.limit)); return@setOnClickListener
            }
            send.isEnabled = false
            val room = active.place.id
            val reply = replyTarget
            val encryptedText = if (reply == null) value else JSONObject()
                .put("belka_reply_v1", JSONObject()
                    .put("id", reply.id)
                    .put("author", reply.author)
                    .put("text", reply.body.take(240)))
                .put("text", value).toString()
            val now = android.os.SystemClock.elapsedRealtime()
            messageRetries.entries.removeAll { now - it.value.at > 3_600_000L }
            val requestId = messageRetries[room]?.takeIf { it.content == encryptedText }?.id ?: java.util.UUID.randomUUID().toString()
            if (messageRetries.size >= 128 && !messageRetries.containsKey(room)) messageRetries.remove(messageRetries.keys.first())
            messageRetries[room] = MessageRetry(encryptedText, requestId, now)
            draft.text.clear()
            replyTarget = null
            replyBanner.visibility = View.GONE
            var sentId = -1L
            request({ api ->
                val keys = api.get("/conversations/$room/keys") as JSONArray
                val sent = api.post("/conversations/$room/messages", obj("payload" to person.encrypt(room, encryptedText, keys), "request_id" to requestId)) as? JSONObject
                sentId = sent?.optLong("id") ?: -1L
                sent
            }, onError = sendError@{
                send.isEnabled = true
                if (identity !== person) return@sendError
                val next = chatDrafts[room].orEmpty()
                val restored = raw + if (next.isEmpty()) "" else " " + next
                chatDrafts[room] = restored
                if ((page as? Page.Chat)?.place?.id == room) currentComposer?.let {
                    it.setText(restored)
                    it.setSelection(it.text.length)
                }
                if (currentComposer === draft && replyTarget == null && reply != null) {
                    replyTarget = reply
                    replyBanner.visibility = View.VISIBLE
                }
                toast(it.message)
            }) {
                if (identity === person && messageRetries[room]?.id == requestId) messageRetries.remove(room)
                if (sentId > 0) ownDraftCache[sentId] = value
                send.isEnabled = true
                reloadChat()
            }
        }
        compose.addView(send)
        val voiceBar = horizontal().apply {
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val voiceTime = text("● 0:00 / 0:30", 14, BelkaStyle.danger, bold = true)
        voiceBar.addView(voiceTime, LinearLayout.LayoutParams(0, -2, 1f))
        voiceBar.addView(button(L10n.t(R.string.belka_str_051)) { finishVoiceRecord(false) })
        voiceBar.addView(button(L10n.t(R.string.belka_str_212)) { finishVoiceRecord(true) }.apply { setTextColor(accent) })
        voiceBarView = voiceBar
        voiceTimerView = voiceTime
        content.addView(voiceBar)
        content.addView(compose)
        frame(content, compose, list)
        startChatDots(list)
        reloadChat()
    }

    internal fun fmtVoiceDur(sec: Int): String = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

    internal fun parseVoiceMarker(body: String): Pair<Long, Int>? {
        val raw = body.trim()
        if (!raw.startsWith("{\"belka-voice\"")) return null
        return runCatching {
            val o = JSONObject(raw)
            val id = o.optLong("belka-voice")
            if (id > 0) id to o.optInt("dur") else null
        }.getOrNull()
    }

    internal fun startVoiceRecord() {
        if (voiceRecorder != null) return
        val place = (page as? Page.Chat)?.place ?: return
        if (place.kind != "dm") {
            toast(L10n.t(R.string.belka_str_213))
            return
        }
        if (!hasMic()) {
            askMic()
            return
        }
        val useOpus = android.os.Build.VERSION.SDK_INT >= 29
        val file = java.io.File(cacheDir, "voice-${System.currentTimeMillis()}.${if (useOpus) "ogg" else "m4a"}")
        val recorder = MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(if (useOpus) MediaRecorder.OutputFormat.OGG else MediaRecorder.OutputFormat.THREE_GPP)
            recorder.setAudioEncoder(if (useOpus) MediaRecorder.AudioEncoder.OPUS else MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioSamplingRate(24000)
            recorder.setAudioChannels(1)
            recorder.setAudioEncodingBitRate(32000)
            recorder.setMaxDuration(30_000)
            recorder.setOutputFile(file.absolutePath)
            recorder.prepare()
            recorder.start()
        } catch (error: Exception) {
            toast(L10n.t(R.string.belka_fmt_015, error.message))
            runCatching { recorder.release() }
            file.delete()
            return
        }
        voiceRecorder = recorder
        voiceFile = file
        voiceStartedAt = android.os.SystemClock.elapsedRealtime()
        voiceBarView?.visibility = View.VISIBLE
        val runnable = object : Runnable {
            override fun run() {
                if (voiceRecorder == null) return
                val sec = ((android.os.SystemClock.elapsedRealtime() - voiceStartedAt) / 1000).toInt()
                if (sec >= 30) { finishVoiceRecord(true); return }
                voiceTimerView?.text = "● ${fmtVoiceDur(sec)} / 0:30"
                mainHandler.postDelayed(this, 200)
            }
        }
        voiceTimerRunnable = runnable
        mainHandler.post(runnable)
    }

    internal fun finishVoiceRecord(sendIt: Boolean) {
        val recorder = voiceRecorder ?: return
        voiceRecorder = null
        voiceTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        voiceTimerRunnable = null
        voiceBarView?.visibility = View.GONE
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
        val file = voiceFile
        voiceFile = null
        if (file == null) return
        if (!sendIt) {
            file.delete()
            return
        }
        val dur = (((android.os.SystemClock.elapsedRealtime() - voiceStartedAt) / 1000).toInt()).coerceIn(1, 30)
        val person = identity ?: run { file.delete(); return }
        val place = (page as? Page.Chat)?.place ?: run { file.delete(); return }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        val mime = if (file.name.endsWith(".ogg")) "audio/ogg" else "audio/mp4"
        file.delete()
        if (bytes == null || bytes.isEmpty()) {
            toast(L10n.t(R.string.belka_str_214))
            return
        }
        val room = place.id
        request({ api ->
            val (key, packet) = EncryptedBlob.seal("voice", bytes)
            val voiceId = api.uploadVoice(packet, room, dur)
            val keys = api.get("/conversations/$room/keys") as JSONArray
            val marker = obj("belka-voice" to voiceId, "dur" to dur, "key" to key, "mime" to mime)
            api.post(
                "/conversations/$room/messages",
                obj(
                    "payload" to person.encrypt(room, marker.toString(), keys),
                    // Сервер по этому полю привязывает голосовое к сообщению и
                    // удалит само сообщение после прослушивания.
                    "voice_id" to voiceId,
                ),
            )
        }, onError = { toast(L10n.t(R.string.belka_fmt_016, it.message)) }) {
            reloadChat()
        }
    }

    /** Останавливает и отпускает текущий голосовой плеер; безопасно вызывать повторно. */
    internal fun stopVoicePlayer() {
        val player = voicePlayer
        voicePlayer = null
        voicePlayingId = -1
        voicePrepared = false
        runCatching { player?.release() }
        voiceTmpFile?.let { runCatching { it.delete() } }
        voiceTmpFile = null
    }

    /** Долгое нажатие по сообщению: подтверждение и удаление с сервера у всех. */
    internal fun confirmDeleteMessage(item: ChatMessage): Boolean {
        if (item.id <= 0 || !(item.own || isAdmin)) return false
        if (isFinishing || isDestroyed) return false
        val convId = (page as? Page.Chat)?.place?.id ?: return false
        val dialog = alertBuilder()
            .setTitle(L10n.t(R.string.belka_str_215))
            .setMessage(L10n.t(R.string.belka_str_216))
            .setPositiveButton(L10n.t(R.string.belka_str_173)) { _, _ ->
                request(
                    { it.delete("/conversations/$convId/messages/${item.id}") },
                    onError = { toast(it.message) },
                ) { reloadChat() }
            }
            .setNegativeButton(L10n.t(R.string.belka_str_051), null)
            .showThemed()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(BelkaStyle.danger)
        return true
    }

    // ── Обновления: сверка версии с сервером, скачивание и установка ──────

    internal fun currentVersionCode(): Long = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(0L)

    internal fun currentVersionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    internal fun updateAvailable(): Boolean = updateLatestCode > currentVersionCode()

    internal fun updateStatusText(): String {
        val cur = "${currentVersionName()} (${currentVersionCode()})"
        return when {
            !updateChecked -> L10n.t(R.string.belka_fmt_053, cur)
            updateAvailable() -> L10n.t(R.string.belka_fmt_054, updateLatestName, updateLatestCode, cur)
            else -> L10n.t(R.string.belka_fmt_055, cur)
        }
    }

    internal fun refreshUpdateViews() {
        updateStatusView?.text = updateStatusText()
        updateActionButton?.apply {
            val newer = updateAvailable()
            isEnabled = newer
            text = if (newer) L10n.t(R.string.belka_fmt_056, updateLatestName) else L10n.t(R.string.belka_str_217)
        }
    }

    internal fun checkForUpdate(manual: Boolean) {
        if (connection == null) {
            if (manual) toast(L10n.t(R.string.belka_str_218))
            return
        }
        // Ручная проверка должна работать каждый раз: флаг диалога от
        // автоматической проверки при входе больше не блокирует её.
        if (manual) updatePromptShown = false
        updateStatusView?.text = L10n.t(R.string.belka_str_219)
        request({
            (it.get("/updates/android") as? JSONObject) ?: error(L10n.t(R.string.belka_str_220))
        }, onError = { error ->
            updateChecked = false
            refreshUpdateViews()
            if (manual) toast(L10n.t(R.string.belka_fmt_017, error.message))
        }) { info ->
            updateLatestCode = info.optLong("versionCode")
            updateLatestName = info.optString("versionName")
            updateLatestSha = info.optString("sha256")
            updateLatestSize = info.optLong("size")
            updateChecked = true
            refreshUpdateViews()
            when {
                !updateAvailable() -> if (manual) toast(L10n.t(R.string.belka_fmt_018, currentVersionName()))
                manual -> {
                    // «Проверить обновления» снова работает как автоапдейт:
                    // нашлась новая версия на сервере — сразу качаем её.
                    startUpdateFlow()
                }
                else -> {
                    val dismissed = prefs.getLong("updateDismissedCode", 0)
                    if (dismissed < updateLatestCode && !updatePromptShown) showUpdateDialog()
                }
            }
        }
    }

    internal fun showUpdateDialog() {
        if (isFinishing || isDestroyed || updatePromptShown) return
        updatePromptShown = true
        alertBuilder()
            .setTitle(L10n.t(R.string.belka_str_221))
            .setMessage(L10n.t(R.string.belka_fmt_019, updateLatestName, updateLatestCode, currentVersionName(), currentVersionCode()))
            .setPositiveButton(L10n.t(R.string.belka_str_222)) { _, _ -> startUpdateFlow() }
            .setNegativeButton(L10n.t(R.string.belka_str_223)) { _, _ ->
                prefs.edit().putLong("updateDismissedCode", updateLatestCode).apply()
            }
            .showThemed()
    }

    internal fun startUpdateFlow() {
        if (!updateAvailable()) {
            toast(L10n.t(R.string.belka_str_224))
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            updatePendingInstall = true
            runCatching {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName"),
                    )
                )
            }.onFailure { toast(L10n.t(R.string.belka_str_225)) }
            toast(L10n.t(R.string.belka_str_226))
            return
        }
        startUpdateDownload()
    }

    internal fun startUpdateDownload() {
        val api = connection ?: run { toast(L10n.t(R.string.belka_str_005)); return }
        if (updateDownloading) return
        updateDownloading = true
        updateCancel = false
        val bar = android.widget.ProgressBar(this, null, android.R.style.Widget_ProgressBar_Horizontal)
            .apply { max = 100 }
        val status = text(
            if (updateLatestSize > 0) L10n.t(R.string.belka_fmt_020, updateLatestSize / 1048576) else L10n.t(R.string.belka_str_227),
            13, BelkaStyle.muted,
        )
        val body = vertical().apply {
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(bar)
            addView(status)
        }
        val dialog = alertBuilder()
            .setTitle(L10n.t(R.string.belka_fmt_057, updateLatestName))
            .setView(body)
            .setNegativeButton(L10n.t(R.string.belka_str_228)) { _, _ -> updateCancel = true }
            .setCancelable(false)
            .showThemed()
        val dest = File(cacheDir, UpdateApkProvider.FILE_NAME)
        worker.execute {
            val result = runCatching {
                val ok = api.downloadFile("/updates/android/belka.apk", dest, { updateCancel }) { done, total ->
                    runOnUiThread {
                        if (total > 0) bar.progress = (done * 100 / total).toInt().coerceIn(0, 100)
                        status.text = if (total > 0) L10n.t(R.string.belka_fmt_021, done / 1048576, total / 1048576) else L10n.t(R.string.belka_str_227)
                    }
                }
                if (!ok || updateCancel) return@runCatching false
                if (updateLatestSha.isNotBlank()) {
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    dest.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            digest.update(buffer, 0, read)
                        }
                    }
                    val hex = digest.digest().joinToString("") { "%02x".format(it) }
                    check(hex.equals(updateLatestSha, ignoreCase = true)) { L10n.t(R.string.belka_str_229) }
                }
                // The installer enforces signature equality; additionally make
                // sure the downloaded file is a newer build of this package.
                @Suppress("DEPRECATION")
                val archive = packageManager.getPackageArchiveInfo(dest.absolutePath, 0)
                @Suppress("DEPRECATION")
                val currentCode = packageManager.getPackageInfo(packageName, 0).versionCode
                check(archive != null && archive.packageName == packageName && archive.versionCode > currentCode) {
                    L10n.t(R.string.belka_str_229)
                }
                true
            }
            runOnUiThread {
                updateDownloading = false
                runCatching { dialog.dismiss() }
                when {
                    updateCancel -> {
                        dest.delete()
                        toast(L10n.t(R.string.belka_str_230))
                    }
                    result.isSuccess && result.getOrDefault(false) -> installUpdateApk(dest)
                    else -> {
                        dest.delete()
                        toast(L10n.t(R.string.belka_fmt_022, result.exceptionOrNull()?.message.orEmpty()))
                    }
                }
            }
        }
    }

    internal fun installUpdateApk(file: File) {
        runCatching {
            val uri = Uri.parse("content://${UpdateApkProvider.AUTHORITY}/${UpdateApkProvider.FILE_NAME}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure { toast(L10n.t(R.string.belka_fmt_023, it.message)) }
    }

    /** Статус голосового — иконки Belka вместо разрозненных эмодзи. */
    internal fun Button.setVoiceState(playing: Boolean, played: Boolean) {
        val icon = if (playing) BelkaIcon.PAUSE else if (played) BelkaIcon.CHECK else BelkaIcon.PLAY
        foreground = icon.drawable(BelkaStyle.ink, dp(20))
        foregroundGravity = Gravity.CENTER
        contentDescription = if (playing) L10n.t(R.string.belka_str_228) else L10n.t(R.string.belka_str_227)
    }

    /** После прослушивания чужого голосового запускаем следующий по порядку. */
    internal fun playNextVoiceAfter(messageId: Long) {
        if (!prefs.getBoolean("voiceAutoPlay", true)) return
        val adapter = messageAdapter ?: return
        val next = (0 until adapter.count).asSequence().mapNotNull { index ->
            val item = adapter.getItem(index) ?: return@mapNotNull null
            val voice = parseVoiceMarker(item.body) ?: return@mapNotNull null
            Triple(item, voice.first, item.own)
        }.firstOrNull { (item, voiceId, own) ->
            item.id > messageId && !own && voiceId !in listenedVoices && voiceButtons.containsKey(voiceId)
        } ?: return
        playVoiceMessage(next.second, next.first, voiceButtons.getValue(next.second))
    }

    internal fun playVoiceMessage(id: Long, item: ChatMessage, buttonView: Button) {
        val messageId = item.id
        val own = item.own
        val active = voicePlayer
        if (active != null && voicePlayingId == id) {
            // Пауза/продолжение: плеер мог не подготовиться (prepareAsync) или
            // уйти в Error — голый start()/isPlaying() там бросает IllegalStateException.
            runCatching {
                if (active.isPlaying) {
                    active.pause()
                    if (buttonView.tag as? Long == id) buttonView.setVoiceState(false, false)
                } else if (voicePrepared) {
                    active.start()
                    if (buttonView.tag as? Long == id) buttonView.setVoiceState(true, false)
                }
            }.onFailure {
                stopVoicePlayer()
                if (buttonView.tag as? Long == id) buttonView.setVoiceState(false, false)
                toast(L10n.t(R.string.belka_str_231))
            }
            return
        }
        val cached = voiceCache[id]
        if (cached != null) {
            playVoiceBytes(id, messageId, cached, buttonView, own)
            return
        }
        val revision = attachmentRevision
        val key = JSONObject(item.body).optString("key")
        request({
            val bytes = it.getBytes("/voice-messages/$id")
            if (key.isEmpty()) bytes else EncryptedBlob.open("voice", key, bytes)
        }, onError = {
            if (!own && it is RequestFailure && it.status == 404) {
                listenedVoices.add(id)
                if (buttonView.tag as? Long == id) {
                    buttonView.setVoiceState(false, true)
                    buttonView.isEnabled = false
                }
            }
            toast(L10n.t(R.string.belka_str_232))
        }) { bytes ->
            if (revision != attachmentRevision) return@request
            voiceCache[id] = bytes
            // Кэш голосовых в RAM не бездонный: держим только последние записи.
            if (voiceCache.size > 12) voiceCache.keys.filter { it != id }.take(voiceCache.size - 12)
                .forEach { voiceCache.remove(it) }
            playVoiceBytes(id, messageId, bytes, buttonView, own)
        }
    }

    internal fun playVoiceBytes(id: Long, messageId: Long, bytes: ByteArray, buttonView: Button, own: Boolean) {
        stopVoicePlayer()
        val tmp = java.io.File(cacheDir, "voice-play-$id.bin")
        voiceTmpFile = tmp
        runCatching {
            tmp.writeBytes(bytes)
            val player = MediaPlayer()
            voicePlayer = player
            voicePlayingId = id
            voicePrepared = false
            player.setDataSource(tmp.absolutePath)
            player.setOnPreparedListener { mp ->
                if (voicePlayer !== mp) { runCatching { mp.release() }; return@setOnPreparedListener }
                voicePrepared = true
                runCatching { mp.start() }
                    .onFailure { runCatching { mp.release() } }
                if (buttonView.tag as? Long == id) buttonView.setVoiceState(true, false)
            }
            player.setOnCompletionListener {
                if (voicePlayer !== it) { runCatching { it.release() }; return@setOnCompletionListener }
                voicePlayer = null
                voicePlayingId = -1
                voicePrepared = false
                runCatching { it.release() }
                runCatching { tmp.delete() }
                if (voiceTmpFile === tmp) voiceTmpFile = null
                if (own) {
                    // Отправитель может переслушивать своё голосовое сколько угодно:
                    // кэш и кнопку не трогаем, /listened не шлём (сервер и так игнорирует).
                    if (buttonView.tag as? Long == id) buttonView.setVoiceState(false, false)
                } else {
                    voiceCache.remove(id)
                    listenedVoices.add(id)
                    if (buttonView.tag as? Long == id) {
                        buttonView.setVoiceState(false, true)
                        buttonView.isEnabled = false
                    }
                    // Дослушал до конца: сервер удалит файл, голосовое и само сообщение.
                    request({ api -> api.post("/voice-messages/$id/listened", obj("message_id" to messageId)) }, onError = {}) { }
                    playNextVoiceAfter(messageId)
                }
            }
            player.setOnErrorListener { p, _, _ ->
                if (voicePlayer === p) {
                    voicePlayer = null
                    voicePlayingId = -1
                    voicePrepared = false
                    runCatching { tmp.delete() }
                    if (voiceTmpFile === tmp) voiceTmpFile = null
                    if (buttonView.tag as? Long == id) {
                        buttonView.setVoiceState(false, false)
                        buttonView.isEnabled = true
                    }
                    toast(L10n.t(R.string.belka_str_231))
                }
                runCatching { p.release() }
                true
            }
            // prepareAsync: синхронный prepare() на UI-потоке вешал интерфейс
            // на webm/opus с части устройств — выглядело как краш при прослушивании.
            player.prepareAsync()
        }.onFailure {
            stopVoicePlayer()
            toast(L10n.t(R.string.belka_str_231))
        }
    }

    /** Пока диалог грузится — точки в пустом списке оживают, как на сайте. */
    internal fun startChatDots(list: ListView) {
        stopChatDots()
        var step = 0
        val runnable = object : Runnable {
            override fun run() {
                if (messageAdapter?.isEmpty != true) return
                step = (step + 1) % 3
                (list.emptyView as? TextView)?.text =
                    L10n.t(R.string.belka_str_233) + ".".repeat(step + 1)
                mainHandler.postDelayed(this, 450)
            }
        }
        chatDotsRunnable = runnable
        mainHandler.postDelayed(runnable, 450)
    }

    internal fun stopChatDots() {
        chatDotsRunnable?.let { mainHandler.removeCallbacks(it) }
        chatDotsRunnable = null
    }

    internal fun loadOlderChat() {
        val active = page as? Page.Chat ?: return
        val person = identity ?: return
        val adapter = messageAdapter ?: return
        val firstId = (0 until adapter.count).asSequence()
            .mapNotNull { adapter.getItem(it)?.id?.takeIf { id -> id > 0 } }
            .minOrNull() ?: return
        if (!hasMoreChatMessages || loadingOlderMessages) return
        loadingOlderMessages = true
        val firstChildTop = messageView?.getChildAt(0)?.top ?: 0
        request({ api ->
            (api.get("/conversations/${active.place.id}/messages?before=$firstId") as JSONArray).objects()
                .map { row -> parseChatRow(row, person, active.place.server) }
        }, onError = {
            loadingOlderMessages = false
            toast(it.message)
        }) { older ->
            loadingOlderMessages = false
            if (page == active && messageAdapter === adapter) {
                val firstVisible = messageView?.firstVisiblePosition ?: 0
                val knownIds = (0 until adapter.count).mapNotNull { adapter.getItem(it)?.id }.toHashSet()
                val fresh = older.filter { it.id > 0 && it.id !in knownIds }
                adapter.setNotifyOnChange(false)
                for (message in fresh.asReversed()) adapter.insert(message, 0)
                adapter.notifyDataSetChanged()
                hasMoreChatMessages = older.size >= 100
                if (fresh.isNotEmpty()) messageView?.setSelectionFromTop(firstVisible + fresh.size, firstChildTop)
            }
        }
    }

    internal fun fmtCallDuration(totalSeconds: Long): String {
        val secs = totalSeconds.coerceAtLeast(0)
        val hours = secs / 3600
        val minutes = (secs % 3600) / 60
        val seconds = secs % 60
        return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }

    internal fun parseChatRow(row: JSONObject, person: Identity, serverId: Long?): ChatMessage {
        val system = row.optJSONObject("system")
        if (system != null && system.optString("kind") == "call") {
            return ChatMessage(
                "", "", row.optLong("created_at"), false, 0L,
                BelkaStyle.ink, serverId, row.optLong("id"),
                systemStatus = system.optString("status"),
                systemGroup = system.optBoolean("group"),
                systemDuration = system.optLong("duration"),
                systemCallerId = system.optLong("caller_id"),
                systemCallerName = system.optString("caller_name"),
            )
        }
        val decrypted = runCatching { person.decrypt(row) }.getOrElse { error ->
            if (row.optLong("user_id") == person.id)
                ownDraftCache[row.optLong("id")] ?: L10n.t(R.string.belka_fmt_024, error.message.orEmpty())
            else L10n.t(R.string.belka_fmt_024, error.message.orEmpty())
        }
        val (text, reply, replyToId) = unwrapReply(decrypted)
        return ChatMessage(
            userLabel(row), text, row.optLong("created_at"), row.optLong("user_id") == person.id,
            row.optLong("user_id"), roleColorOf(row), serverId, row.optLong("id"),
            authorEmoji = row.optString("avatar_emoji"),
            reactions = row.optJSONArray("reactions")?.objects().orEmpty(),
            replyPreview = reply,
            replyToId = replyToId,
        )
    }

    internal fun appendLiveChatMessage(data: JSONObject): Boolean {
        val active = page as? Page.Chat ?: return false
        val person = identity ?: return false
        val adapter = messageAdapter ?: return false
        if (data.optLong("conversation_id") != active.place.id) return false
        val message = parseChatRow(data, person, active.place.server)
        val list = messageView
        val bottom = adapter.count == 0 || list?.lastVisiblePosition == adapter.count - 1
        val existing = (0 until adapter.count).firstOrNull { adapter.getItem(it)?.id == message.id && message.id > 0 }
        adapter.setNotifyOnChange(false)
        if (existing != null) adapter.remove(adapter.getItem(existing))
        adapter.add(message)
        adapter.notifyDataSetChanged()
        if (bottom) list?.setSelection(adapter.count - 1)
        return true
    }

    internal fun unwrapReply(value: String): Triple<String, String?, Long?> = runCatching {
        val envelope = JSONObject(value)
        val quote = envelope.optJSONObject("belka_reply_v1") ?: return Triple(value, null, null)
        val body = envelope.optString("text")
        if (body.isEmpty()) return Triple(value, null, null)
        Triple(
            body,
            "↪ ${quote.optString("author")}: ${quote.optString("text")}",
            quote.optLong("id").takeIf { it > 0 },
        )
    }.getOrElse { Triple(value, null, null) }

    /** Переход к исходному сообщению по клику на цитату в ответе. */
    internal fun scrollToMessage(id: Long) {
        val list = messageView ?: return
        val adapter = messageAdapter ?: return
        val position = (0 until adapter.count).firstOrNull { adapter.getItem(it)?.id == id }
        if (position == null) {
            toast(L10n.t(R.string.belka_str_reply_original_missing))
            return
        }
        list.setSelection(position)
        list.post {
            val view = list.getChildAt(position - list.firstVisiblePosition) ?: return@post
            val previous = view.background
            view.setBackgroundColor(BelkaStyle.mix(BelkaStyle.surface, accent, .28f))
            list.postDelayed({ view.background = previous }, 1200)
        }
    }

    internal fun reloadChat() {
        val active = page as? Page.Chat ?: return
        val person = identity ?: return
        val adapter = messageAdapter ?: return
        if (refreshing) { refreshAgain = true; return }
        refreshing = true
        val refresh = {
            stopChatDots()
            refreshing = false
            if (refreshAgain) { refreshAgain = false; reloadChat() }
        }
        request({ api ->
            (api.get("/conversations/${active.place.id}/messages") as JSONArray).objects()
                .map { row -> parseChatRow(row, person, active.place.server) }
        }, onError = { toast(it.message); refresh() }) { messages ->
            if (page == active && messageAdapter === adapter) {
                val list = messageView
                val bottom = adapter.isEmpty || list?.lastVisiblePosition == adapter.count - 1
                (list?.emptyView as? TextView)?.text = L10n.t(R.string.belka_str_234)
                adapter.setNotifyOnChange(false)
                adapter.clear()
                adapter.addAll(messages)
                adapter.notifyDataSetChanged()
                hasMoreChatMessages = messages.size >= 100
                loadingOlderMessages = false
                if (bottom && messages.isNotEmpty()) list?.setSelection(messages.lastIndex)
            }
            refresh()
        }
    }

    internal fun handleVideoFrame(userId: Long, kind: Int, bytes: ByteArray) {
        if (userId == 0L || (kind != 1 && kind != 2)) return
        if (page != Page.Call) return
        val call = calls ?: return
        val room = call.place?.id ?: return
        val revision = serial
        val key = userId * 10 + kind
        videoFrames.offer(key, bytes, {
            serial == revision && page == Page.Call && calls === call && call.place?.id == room
        }) { bitmap -> offerFrame(key, userId, kind, bitmap) }
    }

    /** Кладёт кадр в pending и ставит один UI-runnable на ключ: устаревшие кадры схлопываются. */
    internal fun offerFrame(key: Long, userId: Long, kind: Int, bitmap: android.graphics.Bitmap) {
        val replaced = pendingFrames.put(key, bitmap)
        // Заменённый pending ещё не показывался — его битмап можно сразу отпустить.
        if (replaced != null && replaced !== bitmap) runCatching { replaced.recycle() }
        if (!framePosted.add(key)) return
        runOnUiThread {
            framePosted.remove(key)
            val bmp = pendingFrames.remove(key) ?: return@runOnUiThread
            showFrame(key, userId, kind, bmp)
        }
    }

    /** Только UI-поток: latestFrames/videoViews/перестройка плейтов при повороте кадра. */
    internal fun showFrame(key: Long, userId: Long, kind: Int, bitmap: android.graphics.Bitmap) {
        if (isDestroyed) { runCatching { bitmap.recycle() }; return }
        val previous = latestFrames[key]
        val isFirst = previous == null
        // Собеседник повернул телефон: ориентация кадра сменилась —
        // плейт должен перестроиться под новый аспект (горизонталь),
        // иначе картинка останется узкой с полями до следующего presence.
        val flipped = previous != null &&
            ((previous.width > previous.height) != (bitmap.width > bitmap.height))
        latestFrames[key] = bitmap
        frameTimes[key] = android.os.SystemClock.elapsedRealtime()
        videoViews[key]?.apply { setImageBitmap(bitmap); visibility = View.VISIBLE }
        // Предыдущий кадр больше никем не рисуется (текущая вьюха уже переключена,
        // а перестройка плейтов берёт latestFrames) — отпускаем native-память сразу,
        // иначе на длинном звонке декодер плодит двухмегабайтные битмапы до GC.
        if (previous != null && previous !== bitmap) runCatching { previous.recycle() }
        if (isFirst) {
            // Первый кадр источника: плейт появляется сразу, а не
            // на следующем событии присутствия (было до 5 секунд).
            if (kind == 2 && expandedUserId == null) {
                expandedUserId = userId
                expandedKind = 2
            }
            refreshCallControls()
        } else if (flipped) {
            refreshCallControls()
        }
    }

    internal fun event(type: String, data: JSONObject) {
        val client = calls ?: return
        // Не дёргаем IPC сервиса на каждом speak-событии: только когда
        // реально меняется состав/состояние звонка.
        val serviceRelevant = type in setOf(
            "call_changed", "voice_presence", "voice_user_joined", "voice_user_left",
            "media_ready", "call_accepted", "call_moved", "voice_replaced",
        )
        if (client.place != null && serviceRelevant) {
            pushCallService(projection = screenCapturer != null)
        } else if (client.place == null && callForeground) {
            stopService(Intent(this, CallService::class.java))
            callForeground = false
        }
        if (client.place == null) {
            stopCamera()
            stopScreen()
        }
        when (type) {
            "connection_lost" -> {
                // Сбросим застрявшие флаги загрузки: иначе чат висит на точках.
                refreshing = false
                refreshAgain = false
                loadingOlderMessages = false
                stopChatDots()
                if (page is Page.Chat) reloadChat()
            }
            "connected", "message", "history_reset" -> {
                val conversationId = data.optLong("conversation_id")
                val here = (page as? Page.Chat)?.place?.id == conversationId
                if (type == "history_reset" || (type == "connected" && here)) reloadChat()
                if (type == "message") {
                    // Открытый чат обновляем точечно: не тянем и не расшифровываем
                    // всю историю на каждое новое сообщение.
                    if (here && !appendLiveChatMessage(data)) reloadChat()
                    conversationActivity[conversationId] = data.optLong("created_at").takeIf { it > 0 }
                        ?: System.currentTimeMillis() / 1000
                    val system = data.optJSONObject("system")?.takeIf { it.optString("kind") == "call" }
                    val callerId = system?.optLong("caller_id") ?: 0L
                    val notifyForeign = if (system != null) {
                        system.optString("status") == "missed" && callerId != identity?.id
                    } else data.optLong("user_id") != identity?.id
                    if (here) {
                        // Открытая беседа прочитана; счётчик не прибавляем —
                        // сервер считает непрочитанные сам.
                        request({ it.post("/conversations/$conversationId/read", JSONObject()); Unit }) {
                            cachedChatRows.firstOrNull { it.getLong("id") == conversationId }?.put("unread", 0)
                            refreshChatList()
                        }
                    } else if (notifyForeign) {
                        // Обновляем счётчик локально: не гоняем полный список
                        // бесед по сети на каждое чужое сообщение.
                        val row = cachedChatRows.firstOrNull { it.optLong("id") == conversationId }
                        if (row != null) {
                            row.put("unread", row.optInt("unread") + 1)
                            row.put("updated_at", data.optLong("created_at").takeIf { it > 0 }
                                ?: System.currentTimeMillis() / 1000)
                            refreshChatList()
                        } else {
                            request({ (it.get("/conversations") as JSONArray).objects() }) { loaded ->
                                cachedChatRows = loaded
                                refreshChatList()
                            }
                        }
                    }
                    refreshChatList()
                    if (!here && notifyForeign) {
                        playNotif()
                        val sender = if (system != null) {
                            val mine = callerId == identity?.id
                            when {
                                system.optBoolean("group") -> L10n.t(R.string.belka_str_call_missed_group)
                                mine -> L10n.t(R.string.belka_str_call_no_answer)
                                else -> L10n.t(R.string.belka_str_call_missed)
                            }
                        } else data.optString("display_name").ifBlank { data.optString("username") }
                        showMessageNotification(conversationId, sender)
                    }
                }
            }
            "rtc_state" -> {
                rtcStateOk = data.optBoolean("ok")
                refreshCallControls()
            }
            "presence" -> {
                mainHandler.removeCallbacks(presenceRefresh)
                mainHandler.postDelayed(presenceRefresh, 500)
            }
            "room_invite" -> {
                playNotif()
                toast(L10n.t(R.string.belka_str_room_invite_received))
            }
            "call_invite" -> {
                // Входящий звонк на сервере: тот же рингтон и диалог
                // «принять/отклонить», что и у обычного вызова.
                val inviteId = data.optLong("invite_id")
                val from = data.optString("inviter_name").ifBlank { L10n.t(R.string.belka_str_call_invite_unknown) }
                val channel = data.optString("channel_name")
                if (incoming?.isShowing == true) {
                    request({ it.post("/call-invites/$inviteId/decline", JSONObject()); Unit }) {}
                    return
                }
                startRing()
                incoming = alertBuilder()
                    .setTitle(L10n.t(R.string.belka_str_call_invite_incoming, from))
                    .setMessage(channel)
                    .setNegativeButton(L10n.t(R.string.belka_str_201)) { _, _ ->
                        stopRing()
                        request({ it.post("/call-invites/$inviteId/decline", JSONObject()); Unit }) {}
                    }
                    .setPositiveButton(L10n.t(R.string.belka_str_200)) { _, _ ->
                        stopRing()
                        request({ it.post("/call-invites/$inviteId/accept", JSONObject()) as JSONObject }) { reply ->
                            val place = VoicePlace(
                                reply.optLong("voice_conversation_id"),
                                reply.optString("channel_name"), "voice", reply.optLong("server_id"),
                            )
                            calls?.join(place, hasMic())
                            if (calls?.place?.id == place.id) {
                                show(Page.Call, true)
                                if (!hasMic()) askMic()
                            }
                        }
                    }
                    .setOnCancelListener {
                        stopRing()
                        request({ it.post("/call-invites/$inviteId/decline", JSONObject()); Unit }) {}
                    }.showThemed()
            }
            "call_invite_accepted" -> toast(L10n.t(R.string.belka_str_call_invite_accepted))
            "call_declined" -> toast(L10n.t(R.string.belka_str_call_invite_declined))
            "audio_error" -> toast(L10n.t(R.string.belka_str_235))
            "nickname_changed" -> {
                // Новый ник прилетает всем участникам без перезагрузки.
                val uid = data.optLong("user_id")
                val nickname = data.optString("nickname")
                if (uid == identity?.id) {
                    myDisplayName = nickname
                    prefs.edit().putString("myDisplayName", nickname).apply()
                }
                // ids бесед != ids пользователей: перечитываем список, чтобы
                // заголовки личек обновились у всех, кто видит собеседника.
                request({ api -> (api.get("/conversations") as JSONArray).objects() }) { rows ->
                    cachedChatRows = rows
                    refreshChatList()
                }
                refreshChatList()
                if (page == Page.Settings) settingsPage()
                if (page is Page.Chat) reloadChat()
            }
            "call_busy" -> toast(data.optString("message"))
            "voice_error", "call_error", "voice_key_error" -> toast(data.optString("message"))
            "message_deleted" -> {
                // Голосовое дослушано/отменено: сервер удалил само сообщение.
                val goneVoice = data.optLong("voice_id")
                if (goneVoice > 0) {
                    listenedVoices.add(goneVoice)
                    voiceCache.remove(goneVoice)
                    if (voicePlayingId == goneVoice) stopVoicePlayer()
                }
                val deletedConversation = data.optLong("conversation_id")
                val deletedMessage = data.optLong("message_id")
                if ((page as? Page.Chat)?.place?.id == deletedConversation) {
                    val adapter = messageAdapter
                    val index = if (adapter != null && deletedMessage > 0)
                        (0 until adapter.count).firstOrNull { adapter.getItem(it)?.id == deletedMessage }
                    else null
                    if (adapter != null && index != null) {
                        adapter.setNotifyOnChange(false)
                        adapter.remove(adapter.getItem(index))
                        adapter.notifyDataSetChanged()
                    } else if (deletedMessage <= 0) {
                        reloadChat()
                    }
                }
            }
            "message_reactions" -> {
                if ((page as? Page.Chat)?.place?.id == data.optLong("conversation_id")) reloadChat()
            }
            "conversation_deleted" -> {
                val deletedId = data.optLong("conversation_id")
                val currentPage = page
                if ((currentPage as? Page.Chat)?.place?.id == deletedId) {
                    show(Page.Directory(L10n.t(R.string.belka_str_040)))
                } else if (currentPage is Page.Directory) {
                    show(currentPage)
                }
            }
            "server_membership_changed" -> {
                val serverId = data.optLong("server_id")
                val removed = data.optJSONArray("removed_channels")
                val removedIds = (0 until (removed?.length() ?: 0)).mapNotNull { removed?.optLong(it) }.toSet()
                val place = calls?.place
                if (place?.server == serverId && (removedIds.isEmpty() || place.id in removedIds)) {
                    calls?.hangup()
                }
                val currentPage = page
                when {
                    currentPage is Page.Server && currentPage.id == serverId -> {
                        toast(L10n.t(R.string.belka_str_left_server))
                        show(Page.Directory(L10n.t(R.string.belka_str_094)), true)
                    }
                    currentPage is Page.Members && currentPage.id == serverId ->
                        show(Page.Directory(L10n.t(R.string.belka_str_094)), true)
                    currentPage is Page.Chat && currentPage.place.server == serverId
                        && (removedIds.isEmpty() || currentPage.place.id in removedIds) ->
                        show(Page.Directory(L10n.t(R.string.belka_str_094)), true)
                }
            }
            "server_roster_changed" -> {
                val serverId = data.optLong("server_id")
                val currentPage = page
                if (currentPage is Page.Server && currentPage.id == serverId) show(currentPage)
                if (currentPage is Page.Members && currentPage.id == serverId) show(currentPage)
            }
            "channel_created" -> {
                val serverId = data.optLong("server_id")
                if ((page as? Page.Server)?.id == serverId) show(page)
            }
            "channel_deleted" -> {
                val serverId = data.optLong("server_id")
                val channelId = data.optLong("id")
                val currentPage = page
                if (currentPage is Page.Server && currentPage.id == serverId) show(currentPage)
                else if (currentPage is Page.Chat && currentPage.place.id == channelId) {
                    show(Page.Directory(L10n.t(R.string.belka_str_094)), true)
                }
                if (calls?.place?.id == channelId) calls?.hangup()
            }
            "member_role_changed" -> {
                val serverId = data.optLong("server_id")
                if ((page as? Page.Members)?.id == serverId) show(page)
            }
            "voice_signal" -> {
                val signal = data.optJSONObject("signal") ?: JSONObject()
                if (signal.optString("type") == "media") {
                    val from = data.optLong("from_user")
                    if (!signal.optBoolean("camera")) {
                        latestFrames.remove(from * 10 + 1)
                        // Pending-кадр мог ещё ждать UI: без очистки он воскрешал
                        // плейт выключенной камеры сразу после сигнала.
                        pendingFrames.remove(from * 10 + 1)?.let { runCatching { it.recycle() } }
                        frameTimes.remove(from * 10 + 1)
                        if (expandedUserId == from && expandedKind == 1) expandedUserId = null
                    }
                    if (!signal.optBoolean("screen")) {
                        latestFrames.remove(from * 10 + 2)
                        pendingFrames.remove(from * 10 + 2)?.let { runCatching { it.recycle() } }
                        frameTimes.remove(from * 10 + 2)
                        if (expandedUserId == from && expandedKind == 2) expandedUserId = null
                    }
                }
            }
            "voice_user_left" -> {
                val gone = data.optLong("user_id")
                latestFrames.keys.removeAll { it / 10 == gone }
                pendingFrames.keys.removeAll { it / 10 == gone }
                frameTimes.keys.removeAll { it / 10 == gone }
                videoViews.keys.removeAll { it / 10 == gone }
                if (expandedUserId == gone) expandedUserId = null
            }
        }
        if (client.pending != null && client.pending?.id != incomingId) callPrompt(client)
        else if (client.pending == null) {
            stopRing()
            incoming?.dismiss()
            incoming = null
            incomingId = null
        }
        if (type in listOf("call_accepted", "call_moved") && client.place != null && page != Page.Call) show(Page.Call, true)
        if (page == Page.Call && client.place == null) goBack()
        // Лёгкие события не перестраивают весь UI звонка — только состав
        // и состояние медиа требуют полного обновления плиток.
        // voice_speaking должен перерисовывать плитки: без этого флаг говорящего
        // сохранялся в Calls.members, но в интерфейсе никогда не отображался.
        if (type !in setOf("voice_activity",
                "nickname_changed", "message_reactions", "message")) {
            refreshCallControls()
        }
    }

    /** Наша мелодия звонка, а не системный рингтон телефона. */
    internal fun startRing() {
        if (!prefs.getBoolean("ringSound", true)) return
        if (runCatching { ringtone?.isPlaying == true }.getOrDefault(false)) return
        stopRing()
        ringtone = runCatching {
            android.media.MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                try {
                    val descriptor = resources.openRawResourceFd(R.raw.ring) ?: error("Ringtone resource unavailable")
                    descriptor.use { fd ->
                        setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                    }
                    isLooping = true
                    setVolume(1f, 1f)
                    prepare()
                    setOnCompletionListener { stopRing() }
                    start()
                } catch (error: Exception) {
                    release()
                    throw error
                }
            }
        }.onFailure { android.util.Log.w("belka-sound", "ring failed", it) }.getOrNull()
    }

    internal fun stopRing() {
        runCatching { ringtone?.stop() }
        runCatching { ringtone?.release() }
        ringtone = null
    }

    /** Летящие эмодзи поверх интерфейса звонка. */


    /** Уведомление только с именем отправителя — текст сообщений E2E и сервер его не видит. */
    internal fun showMessageNotification(conversationId: Long, sender: String) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(
                "belka-msg", L10n.t(R.string.belka_msg_channel), NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        val open = PendingIntent.getActivity(
            this, conversationId.toInt(),
            Intent(this, NativeActivity::class.java)
                .setAction("belka_open_chat")
                .putExtra("conversation_id", conversationId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val note = Notification.Builder(this, "belka-msg")
            .setSmallIcon(R.drawable.belka)
            .setContentTitle(L10n.t(R.string.belka_fmt_new_msg, sender))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify("belka-msg-$conversationId", conversationId.toInt(), note)
    }

    internal fun playNotif() {
        if (!prefs.getBoolean("notifSound", true)) return
        if (ringtone?.isPlaying == true) return
        runCatching { notifPlayer?.release() }
        notifPlayer = runCatching {
            android.media.MediaPlayer.create(this, R.raw.notif)?.apply {
                setOnCompletionListener { runCatching { it.release() }; if (notifPlayer === it) notifPlayer = null }
                start()
            }
        }.onFailure { android.util.Log.w("belka-sound", "notif failed", it) }.getOrNull()
    }

    internal fun callPrompt(client: Calls) {
        // Диалог на умирающей активити бросает BadTokenException при show().
        if (isFinishing || isDestroyed) return
        val place = client.pending ?: return
        incomingId = place.id
        if (!client.outgoing) startRing()
        incoming = alertBuilder()
            .setTitle(if (client.outgoing) L10n.t(R.string.belka_fmt_025, place.name) else L10n.t(R.string.belka_fmt_026, place.name))
            .setNegativeButton(if (client.outgoing) L10n.t(R.string.belka_str_228) else L10n.t(R.string.belka_str_201)) { _, _ -> client.decline() }
            .apply {
                if (!client.outgoing) setPositiveButton(L10n.t(R.string.belka_str_200)) { _, _ ->
                    client.accept(hasMic())
                    if (client.place != null) show(Page.Call, true)
                    if (!hasMic()) askMic()
                }
            }.setOnCancelListener { client.decline() }.showThemed()
    }

    internal fun callPage() {
        val client = calls ?: return
        val destination = client.place
        if (destination == null) { goBack(); return }
        val content = vertical()
        val top = header(content, destination.name, true, L10n.t(R.string.belka_str_236))
        // Добавление друга в личный звонок превращает его в групповой
        // (сервер шлёт call_moved) — показываем кнопку в обоих случаях.
        top.addView(iconButton(BelkaIcon.ADD, L10n.t(R.string.belka_str_call_add_friend)) {
            inviteFriendToCall(client)
        })
        val labelRow = horizontal().apply { setPadding(dp(18), dp(10), dp(12), dp(4)) }
        callLabel = text("", 13, BelkaStyle.muted).also {
            labelRow.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
        }
        content.addView(labelRow)


        peopleList = vertical().apply { setPadding(dp(10), dp(4), dp(10), dp(12)) }
        content.addView(ScrollView(this).apply { addView(peopleList) }, LinearLayout.LayoutParams(-1, 0, 0.45f))

        val bar = dock()
        micButton = button("") { if (hasMic()) client.toggleMic() else askMic() }
        earsButton = button("") { client.toggleDeafen() }
        cameraButton = button("") { toggleCamera() }.apply {
            setOnLongClickListener { flipCamera(); true }
        }
        screenButton = button("") { toggleScreen() }
        speakerButton = button("") { calls?.toggleSpeaker() }
        val hangup = button("") { client.hangup() }
        callControl(hangup, BelkaIcon.HANG_UP, L10n.t(R.string.belka_str_237), danger = true)
        bar.gravity = Gravity.CENTER_HORIZONTAL
        listOfNotNull(micButton, earsButton, cameraButton, screenButton, speakerButton, hangup).forEach {
            bar.addView(it, LinearLayout.LayoutParams(dp(52), dp(52)).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        content.addView(bar)
        frame(content)
        refreshCallControls()
        startCallTicker()
    }

    /** Список друзей с аватарками — общий для добавления в звонок и в группу. */
    internal fun friendPicker(title: String, excludeIds: Set<Long> = emptySet(), onPick: (JSONObject) -> Unit) {
        request({ (it.get("/friends") as JSONArray).objects() }) { friends ->
            if (friends.isEmpty()) { toast(L10n.t(R.string.belka_str_093)); return@request }
            val body = vertical().apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
            val scroll = ScrollView(this).apply { addView(body) }
            lateinit var picker: AlertDialog
            picker = alertBuilder().setTitle(title)
                .setView(scroll).setNegativeButton(L10n.t(R.string.belka_str_121), null).create()
            friends.forEach { friend ->
                if (friend.optLong("id") in excludeIds) return@forEach
                val name = friend.optString("display_name").ifBlank { friend.optString("username") }
                val row = horizontal().apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    addView(avatar(name, friend.optString("avatar_emoji"), BelkaIcon.FRIENDS, 40))
                    addView(text(name, 15, bold = true).apply {
                        setPadding(dp(10), dp(8), 0, 0)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    isClickable = true
                    setOnClickListener {
                        picker.dismiss()
                        onPick(friend)
                    }
                }
                body.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            picker.showThemed()
        }
    }

    internal fun inviteFriendToCall(client: Calls) {
        // Уже участвующих в звонке не показываем: сервер всё равно отклонит,
        // а старый клиент из-за call_error выходил из своего же звонка.
        val inCall = client.members.map { it.optLong("user_id") }.toSet() + listOfNotNull(identity?.id)
        val place = client.place
        friendPicker(L10n.t(R.string.belka_str_call_add_friend), inCall) { friend ->
            // У серверного голосового канала нет обычной переписки для call_add:
            // шлём отдельное приглашение, приняв которое человек зайдёт и
            // на сервер, и в этот же канал.
            if (place?.server != null) {
                request({
                    it.post("/call-invites", obj(
                        "voice_conversation_id" to place.id,
                        "to_user" to friend.getLong("id"),
                    )); Unit
                }) { toast(L10n.t(R.string.belka_str_call_invite_sent)) }
            } else {
                client.addFriendToCall(friend.optString("username"))
            }
        }
    }

    /**
     * Порог «источник умер» для плейта. Демке (kind 2) даём дольше: отправитель
     * при повороте телефона пересоздаёт виртуальный дисплей, и пауза кадров
     * в 1–2 с на слабом устройстве не должна показывать чёрный провал —
     * последний кадр остаётся на экране, пока источник реально жив.
     */
    internal fun frameStaleLimit(key: Long): Long = if (key % 10L == 2L) 5000 else 2500

    /** Раз в секунду: источник без кадров дольше порога убираем из интерфейса. */
    internal fun startCallTicker() {
        callTicker?.let { mainHandler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                if (page != Page.Call) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (frameTimes.entries.any { (key, seenAt) -> now - seenAt > frameStaleLimit(key) }) {
                    refreshCallControls()
                }
                mainHandler.postDelayed(this, 1000)
            }
        }
        callTicker = tick
        mainHandler.postDelayed(tick, 1000)
    }

    internal fun refreshCallControls() {
        val client = calls
        val place = client?.place
        // Keep the display awake while our camera is actively broadcasting so
        // the user can see that video remains enabled.
        if (cameraCapturer != null && place != null) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        returnButton?.apply {
            visibility = if (place != null && page != Page.Call) View.VISIBLE else View.GONE
            (tag as? View)?.let {
                val bottom = dp(if (visibility == View.VISIBLE) 66 else 10)
                if (it.paddingBottom != bottom) it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, bottom)
            }
        }
        if (client == null || page != Page.Call) return
        val serverId = client.place?.server
        if (serverId == null) {
            roleColorServerId = null
            roleColors = emptyMap()
        } else if (roleColorServerId != serverId) {
            roleColorServerId = serverId
            roleColors = emptyMap()
            request({
                (it.get("/servers/$serverId/members") as JSONArray).objects()
                    .associate { member -> member.getLong("user_id") to roleColorOf(member) }
            }) { colors ->
                if (roleColorServerId == serverId) {
                    roleColors = colors
                    refreshCallControls()
                }
            }
        }
        peopleList?.apply {
            removeAllViews()
            val me = identity
            val participants = client.members
            // Кадры ушедших участников не держим: фокус на мёртвом юзере
            // иначе замораживал панель (ни плиток, ни новых вебок).
            val validUsers = participants.map { it.optLong("user_id") }.toSet() +
                listOfNotNull(me?.id)
            latestFrames.keys.retainAll { it / 10 in validUsers }
            pendingFrames.keys.retainAll { it / 10 in validUsers }
            if (expandedUserId != null && expandedUserId !in validUsers) expandedUserId = null
            // Плейты с видео копятся колонкой вниз по мере включения вебок.
            videoViews.clear()
            if (me != null && (cameraCapturer != null || latestFrames.containsKey(me.id * 10 + 1))) {
                addView(plateView(me.id, L10n.t(R.string.belka_str_238), 1))
            }
            for (member in participants.filter { it.optLong("user_id") != me?.id }) {
                val userId = member.getLong("user_id")
                val label = userLabel(member)
                if (latestFrames.containsKey(userId * 10 + 2)) {
                    addView(plateView(userId, label, 2))
                }
                if (latestFrames.containsKey(userId * 10 + 1)) {
                    addView(plateView(userId, label, 1))
                }
            }
            // Источник без кадров дольше 3 секунд (камеру выключили молча) —
            // плейт убираем, развёрнутый источник сбрасываем.
            val now = android.os.SystemClock.elapsedRealtime()
            val stale = frameTimes.entries
                .filter { (key, seenAt) -> now - seenAt > frameStaleLimit(key) }.map { it.key }
            if (stale.isNotEmpty()) {
                stale.forEach { key ->
                    latestFrames.remove(key)
                    pendingFrames.remove(key)?.let { runCatching { it.recycle() } }
                    frameTimes.remove(key)
                    if (expandedUserId == key / 10 && expandedKind == (key % 10).toInt()) expandedUserId = null
                }
                // Пересобираем список уже без протухших плейтов.
                removeAllViews()
                for (member in participants.filter { it.optLong("user_id") != me?.id }) {
                    val uid = member.getLong("user_id")
                    if (latestFrames.containsKey(uid * 10 + 2)) addView(plateView(uid, userLabel(member), 2, speaking = member.optBoolean("speaking")))
                    if (latestFrames.containsKey(uid * 10 + 1)) addView(plateView(uid, userLabel(member), 1, speaking = member.optBoolean("speaking")))
                }
                if (me != null && (cameraCapturer != null || latestFrames.containsKey(me.id * 10 + 1))) {
                    addView(plateView(me.id, L10n.t(R.string.belka_str_238), 1, speaking = participants.firstOrNull { it.optLong("user_id") == me.id }?.optBoolean("speaking") == true), 0)
                }
            }
            if (expandedUserId != null && !latestFrames.containsKey(expandedUserId!! * 10 + expandedKind)) {
                expandedUserId = null
            }
            val own = participants.firstOrNull { it.optLong("user_id") == me?.id }
            if (me != null) {
                addView(participantTile(myDisplayName.ifBlank { me.username }, own?.optString("avatar_emoji").orEmpty(),
                    when {
                        client.deafened -> L10n.t(R.string.belka_str_239)
                        client.muted || !hasMic() -> L10n.t(R.string.belka_str_240)
                        else -> L10n.t(R.string.belka_str_238)
                    }, client.muted || client.deafened || !hasMic(),
                    roleColors[me.id] ?: BelkaStyle.ink, me.id, speaking = own?.optBoolean("speaking") == true).apply {
                    setOnClickListener { openProfile(me.id, client.place?.server) }
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                })
            }
            for (member in participants.filter { it.optLong("user_id") != me?.id }) {
                val userId = member.getLong("user_id")
                val deafened = member.optBoolean("deafened")
                val muted = member.optBoolean("admin_muted") || member.optBoolean("self_muted")
                val state = when {
                    member.optBoolean("reconnecting") -> L10n.t(R.string.belka_str_241)
                    deafened -> L10n.t(R.string.belka_str_242)
                    muted -> L10n.t(R.string.belka_str_243)
                    else -> L10n.t(R.string.belka_str_244)
                }
                addView(participantTile(
                    userLabel(member), member.optString("avatar_emoji"), state, deafened || muted,
                    roleColors[userId] ?: BelkaStyle.ink, userId,
                    speaking = member.optBoolean("speaking"),
                ).apply {
                    setOnClickListener { openProfile(userId, client.place?.server) }
                    setOnLongClickListener { participantMenu(member); true }
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                })
            }
        }
        val micOff = client.muted || !hasMic()
        micButton?.let {
            callControl(it, BelkaIcon.MIC, if (micOff) L10n.t(R.string.belka_str_245) else L10n.t(R.string.belka_str_246),
                danger = micOff, crossed = micOff)
        }
        earsButton?.let {
            callControl(it, BelkaIcon.HEADPHONES, if (client.deafened) L10n.t(R.string.belka_str_247) else L10n.t(R.string.belka_str_248),
                danger = client.deafened, crossed = client.deafened)
        }
        cameraButton?.let {
            callControl(it, BelkaIcon.VIDEO, if (cameraCapturer != null) L10n.t(R.string.belka_str_249) else L10n.t(R.string.belka_str_250),
                danger = false, active = cameraCapturer != null)
        }
        screenButton?.let {
            callControl(it, BelkaIcon.SCREEN, if (screenCapturer != null) L10n.t(R.string.belka_str_251) else L10n.t(R.string.belka_str_252),
                danger = false, active = screenCapturer != null)
        }
        speakerButton?.let { button ->
            val loud = client.loudspeaker
            button.text = if (loud) L10n.t(R.string.belka_str_253) else L10n.t(R.string.belka_str_254)
            callControl(
                button, if (loud) BelkaIcon.SOUND else BelkaIcon.PHONE,
                if (loud) L10n.t(R.string.belka_str_255) else L10n.t(R.string.belka_str_256),
                danger = false, active = loud,
            )
        }
        callLabel?.apply {
            val base = if (client.connected) L10n.t(R.string.belka_str_257) else L10n.t(R.string.belka_str_258)
            val transport = when (rtcStateOk) {
                true -> " · " + L10n.t(R.string.belka_str_rtc_active)
                false -> " · " + L10n.t(R.string.belka_str_rtc_relay)
                null -> ""
            }
            text = base + transport
            setTextColor(if (client.connected) BelkaStyle.online else BelkaStyle.muted)
        }
    }

    internal fun patchNotes() {
        request({ (it.get("/patch-notes") as JSONArray).objects() }, onError = { toast(it.message) }) { notes ->
            if (notes.isEmpty() && !isAdmin) { toast(L10n.t(R.string.belka_str_295)); return@request }
            val content = vertical().apply { setPadding(dp(18), dp(12), dp(18), dp(12)) }
            if (isAdmin) {
                fullWidth(content, button(L10n.t(R.string.belka_str_296)) { createPatchNote() })
                content.addView(divider().apply { setPadding(0, dp(8), 0, 0) })
            }
            for (note in notes) {
                val head = note.optString("version").ifBlank { L10n.t(R.string.belka_str_297) } +
                    note.optString("title").takeIf(String::isNotBlank)?.let { " — $it" }.orEmpty()
                content.addView(text(head, 16, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) })
                content.addView(text(note.optString("body"), 14, BelkaStyle.muted))
                if (isAdmin) {
                    fullWidth(content, button(L10n.t(R.string.belka_str_298)) { editPatchNote(note.getLong("id"), note.optString("body")) })
                }
                content.addView(divider().apply { setPadding(0, dp(8), 0, 0) })
            }
            // Кнопки «Закрыть» нет: диалог закрывается тапом мимо и кнопкой назад.
            val dialog = alertBuilder().setTitle(L10n.t(R.string.belka_str_291))
                .setView(ScrollView(this).apply { addView(content) })
                .setCancelable(true).create()
            dialog.showThemed()
            dialog.window?.setBackgroundDrawable(
                InsetDrawable(shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline), dp(12)),
            )
        }
    }

    /** Создание записи патчноута (на вебе эта форма была, в приложении не хватало). */
    internal fun createPatchNote() {
        val version = input(L10n.t(R.string.belka_str_299), InputType.TYPE_CLASS_TEXT)
        val title = input(L10n.t(R.string.belka_str_300), InputType.TYPE_CLASS_TEXT)
        val body = input(L10n.t(R.string.belka_str_301), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 6
        }
        val form = vertical().apply {
            setPadding(dp(18), dp(12), dp(18), dp(8))
            addView(text(L10n.t(R.string.belka_str_302), 12, BelkaStyle.muted))
            addView(version)
            addView(text(L10n.t(R.string.belka_str_300), 12, BelkaStyle.muted).apply { setPadding(0, dp(8), 0, 0) })
            addView(title)
            addView(text(L10n.t(R.string.belka_str_303), 12, BelkaStyle.muted).apply { setPadding(0, dp(8), 0, 0) })
            addView(body)
        }
        alertBuilder().setTitle(L10n.t(R.string.belka_str_304)).setView(form)
            .setPositiveButton(L10n.t(R.string.belka_str_305)) { _, _ ->
                val textBody = body.text.toString().trim()
                if (textBody.isBlank()) { toast(L10n.t(R.string.belka_str_306)); return@setPositiveButton }
                request({
                    it.post("/patch-notes", obj(
                        "version" to version.text.toString().trim(),
                        "title" to title.text.toString().trim(),
                        "body" to textBody,
                    ))
                }) {
                    toast(L10n.t(R.string.belka_str_307)); patchNotes()
                }
            }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
    }

    internal fun editPatchNote(id: Long, current: String) {
        val field = input(L10n.t(R.string.belka_str_301), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            setText(current)
            setSelection(current.length)
            minLines = 6
        }
        alertBuilder().setTitle(L10n.t(R.string.belka_str_308)).setView(dialogBody(field))
            .setPositiveButton(L10n.t(R.string.belka_str_143)) { _, _ ->
                val body = field.text.toString().trim()
                if (body.isBlank()) { toast(L10n.t(R.string.belka_str_306)); return@setPositiveButton }
                request({ it.post("/patch-notes/$id", obj("body" to body)) }) {
                    toast(L10n.t(R.string.belka_str_309)); patchNotes()
                }
            }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
    }

    internal fun configureTotp() {
        val person = identity ?: return
        promptSecret(L10n.t(R.string.belka_str_310)) { password ->
            val secret = Identity.loginSecret(person.username, password)
            if (totpEnabled) {
                prompt(L10n.t(R.string.belka_str_311)) { code ->
                    request({ it.post("/me/totp", obj("login_secret" to secret, "action" to "disable", "code" to code)) }) {
                        totpEnabled = false
                        saveSession()
                        show(Page.Settings)
                        toast(L10n.t(R.string.belka_str_312))
                    }
                }
            } else {
                request({ it.post("/me/totp", obj("login_secret" to secret, "action" to "prepare")) as JSONObject }) { setup ->
                    val token = setup.getString("secret")
                    alertBuilder().setTitle(L10n.t(R.string.belka_str_313))
                        .setMessage(L10n.t(R.string.belka_fmt_059, token))
                        .setPositiveButton(L10n.t(R.string.belka_str_314)) { _, _ ->
                            prompt(L10n.t(R.string.belka_str_315)) { code ->
                                request({ it.post("/me/totp", obj("login_secret" to secret, "action" to "enable", "code" to code)) }) {
                                    totpEnabled = true
                                    saveSession()
                                    show(Page.Settings)
                                    toast(L10n.t(R.string.belka_str_316))
                                }
                            }
                        }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
                }
            }
        }
    }

    internal fun promptSecret(label: String, onSave: (String) -> Unit) {
        val field = input(label, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        alertBuilder().setTitle(label).setView(dialogBody(field))
            .setPositiveButton(L10n.t(R.string.belka_str_314)) { _, _ ->
                field.text.toString().takeIf(String::isNotEmpty)?.let(onSave)
            }.setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
    }

    internal fun saveSession() {
        val person = identity ?: return
        val api = connection ?: return
        runCatching {
            SavedSession(this, api.network, api.baseUrl).write(
                obj("identity" to person.persist(), "cookies" to api.cookiesForStorage()))
        }.onFailure { toast(it.message) }
    }

    internal fun participantMenu(member: JSONObject) {
        val client = calls ?: return
        if (client.place == null) return
        val user = member.getLong("user_id")
        val volume = android.widget.SeekBar(this).apply {
            max = 100
            progress = 100
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: android.widget.SeekBar?, value: Int, userInitiated: Boolean) {
                    if (userInitiated) client.participantVolume(user, value / 100f)
                }
                override fun onStartTrackingTouch(view: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(view: android.widget.SeekBar?) {}
            })
        }
        val body = vertical().apply { setPadding(dp(18), dp(8), dp(18), dp(8)) }
        body.addView(text(L10n.t(R.string.belka_str_317)))
        body.addView(volume)
        val muted = booleanArrayOf(false)
        body.addView(button(L10n.t(R.string.belka_str_318)) { muted[0] = !muted[0]; client.participantMuted(user, muted[0]) })
        if (client.place?.server != null && member.optLong("user_id") != identity?.id) {
            body.addView(button(if (member.optBoolean("admin_muted")) L10n.t(R.string.belka_str_319) else L10n.t(R.string.belka_str_320)) {
                request({ it.post("/voice/${client.place?.id}/mute/$user", obj("muted" to !member.optBoolean("admin_muted"))) }) {
                    toast(L10n.t(R.string.belka_str_321))
                }
            })
        }
        alertBuilder().setTitle(userLabel(member)).setView(body)
            .setPositiveButton(L10n.t(R.string.belka_str_180), null).showThemed()
    }

    internal fun donations() {
        request({ it.get("/donation") as JSONObject }, done = ::donationWindow)
    }

    internal fun donationWindow(data: JSONObject) {
        val links = data.optJSONObject("links") ?: JSONObject()
        val general = data.optString("url")
        val content = vertical().apply {
            setPadding(dp(16), dp(6), dp(16), dp(12))
            isFocusableInTouchMode = true
        }
        content.addView(text(L10n.t(R.string.belka_str_322), 14, BelkaStyle.muted))
        val status = text("", 12, BelkaStyle.muted).apply { setPadding(0, dp(8), 0, dp(8)) }
        content.addView(status)
        content.addView(divider())
        val methods = vertical()
        content.addView(methods)
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = alertBuilder().setTitle(L10n.t(R.string.belka_str_323)).setView(scroll)
            .setNegativeButton(L10n.t(R.string.belka_str_121), null).create()

        fun pay(template: String) {
            // Сумму в модалке не выбираем: {amount} в ссылке просто убираем,
            // актуальную сумму вводят на странице платёжного сервиса.
            val uri = Uri.parse(template.replace("{amount}", ""))
            if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
                toast(L10n.t(R.string.belka_str_324))
                return
            }
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { toast(L10n.t(R.string.belka_str_325)) }
        }

        fun row(label: String, detail: String, icon: BelkaIcon, enabled: Boolean, action: () -> Unit) {
            val method = horizontal().apply {
                background = touch(Color.TRANSPARENT, BelkaStyle.RADIUS)
                setPadding(0, dp(6), dp(4), dp(6))
                isEnabled = enabled
                alpha = if (enabled) 1f else .55f
                if (enabled) {
                    isFocusable = true
                    setOnClickListener { action() }
                }
            }
            method.addView(avatar(label, "", icon, 36))
            method.addView(vertical().apply {
                setPadding(dp(9), 0, dp(4), 0)
                addView(text(label, 14, bold = true))
                addView(text(if (enabled) detail else L10n.t(R.string.belka_str_326), 12, BelkaStyle.muted))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (enabled) method.addView(text("›", 20, BelkaStyle.muted))
            methods.addView(method)
        }

        // Один способ оплаты: сначала общая ссылка проекта, иначе первый
        // настроенный адрес из старых полей.
        val choices = listOf(
            Triple(L10n.t(R.string.belka_str_327), L10n.t(R.string.belka_str_328), general),
            Triple(L10n.t(R.string.belka_str_329), L10n.t(R.string.belka_str_330), links.optString("sbp")),
            Triple(L10n.t(R.string.belka_str_331), L10n.t(R.string.belka_str_332), links.optString("card")),
            Triple(L10n.t(R.string.belka_str_333), L10n.t(R.string.belka_str_334), links.optString("eur").ifBlank { links.optString("usd") }),
        )
        val effective = choices.firstOrNull { it.third.isNotBlank() } ?: Triple(L10n.t(R.string.belka_str_327), L10n.t(R.string.belka_str_326), "")
        row(effective.first, effective.second, BelkaIcon.NEXT, effective.third.isNotBlank()) { pay(effective.third) }
        status.text = if (effective.third.isNotBlank())
            L10n.t(R.string.belka_str_335)
        else L10n.t(R.string.belka_str_336)
        content.addView(text(
            L10n.t(R.string.belka_str_337) +
                L10n.t(R.string.belka_str_338),
            12, BelkaStyle.muted,
        ).apply { setPadding(0, dp(8), 0, dp(8)) })
        fullWidth(content, button(L10n.t(R.string.belka_str_339)) {
            prompt(L10n.t(R.string.belka_str_340)) { platform -> prompt(L10n.t(R.string.belka_str_341)) { sender ->
                request({ it.post("/badge/request", obj("url" to platform, "note" to sender, "kind" to "sponsor")) }) {
                    dialog.dismiss()
                    toast(L10n.t(R.string.belka_str_085))
                }
            } }
        })
        content.addView(divider())
        content.addView(text(L10n.t(R.string.belka_donate_dev_title), 14, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) })
        for ((coin, address) in listOf(
            "BTC" to "bc1qtt67fvj2r8g9u60dxnlvp9q7h4r4cctl0ar7vp",
            "ETH" to "0x09a404df79d3521e6a317d8a455416e442b0a8a9",
            "USDT" to "TBz6d1yGetZfkA9a4C1KphKYtTTjnTS5Zx",
        )) {
            val row = horizontal().apply { setPadding(0, dp(3), 0, dp(3)) }
            row.addView(text("$coin: $address", 12, BelkaStyle.muted))
            content.addView(row)
        }
        if (isAdmin) fullWidth(content, button(L10n.t(R.string.belka_str_342)) { editDonation(data, dialog) })
        dialog.showThemed()
        dialog.window?.apply {
            setBackgroundDrawable(InsetDrawable(shape(BelkaStyle.raised, 14, BelkaStyle.outline), dp(12)))
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        content.requestFocus()
    }

    internal fun editDonation(data: JSONObject, parent: AlertDialog) {
        val content = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        content.addView(text(L10n.t(R.string.belka_str_343), 14, BelkaStyle.muted))
        val links = data.optJSONObject("links") ?: JSONObject()
        content.addView(sectionLabel(L10n.t(R.string.belka_str_344)))
        val field = input(L10n.t(R.string.belka_str_345), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(1000))
            val current = data.optString("url").ifBlank {
                listOf("sbp", "card", "eur", "usd").firstNotNullOfOrNull { links.optString(it).ifBlank { null } }.orEmpty()
            }
            setText(current)
            content.addView(this)
        }
        val edit = alertBuilder().setTitle(L10n.t(R.string.belka_str_342))
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(L10n.t(R.string.belka_str_051), null).setPositiveButton(L10n.t(R.string.belka_str_143), null).showThemed()
        edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            val settings = obj(
                "url" to field.text.toString().trim(),
                // Раньше здесь писались пустые строки: сохранение сбрасывало
                // уже настроенные реквизиты (sb/card/eur/usd).
                "links" to obj(
                    "sbp" to links.optString("sbp"),
                    "card" to links.optString("card"),
                    "eur" to links.optString("eur"),
                    "usd" to links.optString("usd"),
                ),
            )
            button.isEnabled = false
            request({ it.post("/donation", settings) }, onError = {
                button.isEnabled = true
                toast(it.message)
            }) {
                edit.dismiss()
                parent.dismiss()
                donations()
            }
        }
    }

    internal fun reviewRequests() {
        request({ (it.get("/badge/requests") as JSONArray).objects().filter { row ->
            row.optString("status") == "pending"
        } }) { rows ->
            if (rows.isEmpty()) { toast(L10n.t(R.string.belka_str_346)); return@request }
            alertBuilder().setTitle(L10n.t(R.string.belka_str_347))
                .setItems(rows.map { row ->
                    val kind = if (row.optString("kind") == "sponsor") L10n.t(R.string.belka_str_327) else L10n.t(R.string.belka_str_348)
                    "$kind · ${row.optString("display_name").ifBlank { row.optString("username") }} · ${row.optString("url")}"
                }.toTypedArray()) { _, index ->
                    val row = rows[index]
                    val kind = if (row.optString("kind") == "sponsor") L10n.t(R.string.belka_str_327) else L10n.t(R.string.belka_str_348)
                    alertBuilder().setTitle(kind)
                        .setMessage("${row.optString("display_name").ifBlank { row.optString("username") }}\n${row.optString("url")}\n${row.optString("note")}")
                        .setPositiveButton(L10n.t(R.string.belka_str_349)) { _, _ -> reviewRequest(row.getLong("id"), true) }
                        .setNeutralButton(L10n.t(R.string.belka_str_201)) { _, _ -> reviewRequest(row.getLong("id"), false) }
                        .setNegativeButton(L10n.t(R.string.belka_str_121), null).showThemed()
                }.setNegativeButton(L10n.t(R.string.belka_str_121), null).showThemed()
        }
    }

    internal fun reviewRequest(id: Long, approve: Boolean) {
        request({ it.post("/badge/requests/$id/review", obj("approve" to approve)) }) {
            toast(if (approve) L10n.t(R.string.belka_str_350) else L10n.t(R.string.belka_str_351))
            reviewRequests()
        }
    }

    /** Фоновая смена адреса Ygg-инстанса без разрыва интерфейса звонка. */
    internal fun handleYggStall() {
        val current = connection ?: return
        if (current.network != Network.YGG) return
        kotlin.concurrent.thread(name = "belka-ygg-recovery") {
            if (connection === current && calls?.connected != true) {
                current.restartYgg(yggWatchdogAttempt + 1)
            }
        }
    }

    internal fun otherNetwork() = if (network == Network.CLEAR) Network.YGG else Network.CLEAR

    internal fun switchNetworkTo(target: Network) {
        if (target == network) { toast(L10n.t(R.string.belka_fmt_029, target.label)); return }
        if (calls?.place != null || calls?.pending != null) {
            toast(L10n.t(R.string.belka_str_352))
            return
        }
        alertBuilder().setTitle(L10n.t(R.string.belka_fmt_030, target.label))
            .setMessage(
                L10n.t(R.string.belka_fmt_031, (connection?.network ?: network).label, target.label) +
                    L10n.t(R.string.belka_str_353) +
                    L10n.t(R.string.belka_str_354) +
                    L10n.t(R.string.belka_str_355),
            )
            .setPositiveButton(L10n.t(R.string.belka_fmt_032, target.label)) { _, _ ->
                calls?.hangup()
                connectTransport(target)
            }
            .setNegativeButton(L10n.t(R.string.belka_fmt_033, (connection?.network ?: network).label), null).showThemed()
    }

    internal fun switchNetwork() = switchNetworkTo(otherNetwork())

    internal fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    internal fun askMic() = requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10)
    internal fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    internal fun askCamera() = requestPermissions(arrayOf(Manifest.permission.CAMERA), 12)

    internal fun stopCamera() {
        calls?.setCameraOn(false)
        val capturer = cameraCapturer
        cameraCapturer = null
        capturer?.close()
        if (calls?.place != null) pushCallService(projection = screenCapturer != null)
        identity?.id?.let { selfId ->
            latestFrames.remove(selfId * 10 + 1)
            pendingFrames.remove(selfId * 10 + 1)?.let { runCatching { it.recycle() } }
            frameTimes.remove(selfId * 10 + 1)
            runOnUiThread {
                videoViews[selfId * 10 + 1]?.visibility = View.GONE
            }
        }
    }

    internal fun pushCallService(projection: Boolean) {
        val place = calls?.place ?: return
        val intent = Intent(this, CallService::class.java).putExtra("name", place.name)
            .putExtra("microphone", hasMic()).putExtra("projection", projection)
            .putExtra("camera", cameraCapturer != null)
        runCatching {
            if (!callForeground) startForegroundService(intent) else startService(intent)
            callForeground = true
        }
    }

    internal fun stopScreen() {
        calls?.setScreenOn(false)
        val capturer = screenCapturer
        screenCapturer = null
        capturer?.close()
        if (calls?.place != null) pushCallService(projection = false)
    }

    internal fun startCamera() {
        if (calls?.place == null) return
        stopCamera()
        val holder = arrayOfNulls<CameraCapturer>(1)
        val capturer = CameraCapturer(this, { jpeg ->
            calls?.sendVideoFrame(1, jpeg)
            // Своя плитка: тот же кадр показываем себе (декод в фоне камеры,
            // картинку ставим на UI-поток через общий коалесценсер кадров).
            val selfId = identity?.id ?: return@CameraCapturer
            val bitmap = try {
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            } ?: return@CameraCapturer
            offerFrame(selfId * 10 + 1, selfId, 1, bitmap)
        }) {
            // Поздний onStopped старого захвата не должен занулять новый.
            if (cameraCapturer === holder[0]) cameraCapturer = null
            runOnUiThread { refreshCallControls() }
        }
        holder[0] = capturer
        cameraCapturer = capturer
        capturer.start(cameraFront)
        calls?.setCameraOn(true)
        // Тип camera у foreground-службы нужен, пока камера в звонке (фон).
        if (calls?.place != null) pushCallService(projection = screenCapturer != null)
        refreshCallControls()
    }

    internal fun flipCamera() {
        cameraFront = !cameraFront
        prefs.edit().putBoolean("cameraFront", cameraFront).apply()
        if (cameraCapturer != null) {
            // Камера уже в эфире: перезапускаем захват другой стороной.
            stopCamera()
            startCamera()
        }
        refreshCallControls()
        toast(if (cameraFront) L10n.t(R.string.belka_str_356) else L10n.t(R.string.belka_str_357))
    }

    internal fun toggleCamera() {
        if (cameraCapturer != null) {
            stopCamera()
            refreshCallControls()
        } else if (hasCamera()) startCamera()
        else {
            pendingCamera = true
            askCamera()
        }
    }

    internal fun toggleScreen() {
        if (screenCapturer != null) {
            stopScreen()
            refreshCallControls()
        } else {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(), 13)
        }
    }

    internal fun sharePickedFile(uri: Uri) {
        confirmDialog(
            L10n.t(R.string.belka_str_373),
            L10n.t(R.string.belka_str_374),
        ) { sharePickedFileAfterWarning(uri) }
    }

    private fun sharePickedFileAfterWarning(uri: Uri) {
        val active = page as? Page.Chat ?: return
        val account = identity ?: return
        val api = connection ?: return
        val placeId = active.place.id
        val revision = attachmentRevision
        val session = serial
        val maxBytes = 1024L * 1024 * 1024
        fun current(): Boolean = attachmentRevision == revision && serial == session &&
            connection === api && identity === account &&
            (page as? Page.Chat)?.place?.id == placeId
        attachmentWorker.execute {
            if (!current()) return@execute
            var displayName = L10n.t(R.string.belka_str_358)
            var mime: String? = null
            var staged: File? = null
            try {
                val copied = File.createTempFile("share-", ".tmp", cacheDir)
                staged = copied
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && nameIndex >= 0) {
                        cursor.getString(nameIndex)?.takeIf(String::isNotBlank)?.let { displayName = it }
                    }
                }
                mime = contentResolver.getType(uri)
                contentResolver.openInputStream(uri)?.use { input ->
                    copied.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            if (!current() || Thread.currentThread().isInterrupted) return@execute
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) throw java.io.IOException(L10n.t(R.string.belka_str_360))
                            output.write(buffer, 0, read)
                        }
                    }
                } ?: error(L10n.t(R.string.belka_str_359))
                if (!current()) return@execute
                runOnUiThread { toast(L10n.t(R.string.belka_str_361)) }
                val uploaded = runCatching {
                    FileShare.upload(copied, displayName, mime) { status ->
                        if (!current()) throw java.io.InterruptedIOException()
                        runOnUiThread { if (current()) toast(status) }
                    }
                }.getOrElse { error ->
                    runOnUiThread { if (current()) toast(error.message ?: L10n.t(R.string.belka_str_363)) }
                    return@execute
                }
                // Контекст операции неизменяем: поздний результат не должен
                // уйти в другую комнату или под другим аккаунтом.
                if (!current()) return@execute
                val text = FileShare.messageText(displayName, copied.length(), uploaded.url)
                runCatching {
                    val keys = api.get("/conversations/$placeId/keys") as JSONArray
                    if (!current()) return@execute
                    api.post("/conversations/$placeId/messages", obj("payload" to account.encrypt(placeId, text, keys)))
                }.onSuccess {
                    runOnUiThread {
                        if (current()) reloadChat()
                    }
                }.onFailure { error -> runOnUiThread { toast(error.message) } }
            } catch (error: Exception) {
                runOnUiThread { if (current()) toast(error.message ?: L10n.t(R.string.belka_str_359)) }
            } finally {
                staged?.delete()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 21 && resultCode == RESULT_OK) {
            data?.data?.let(::sharePickedFile)
        }
        if (requestCode == 13 && resultCode == RESULT_OK && data != null && calls?.place != null) {
            stopScreen()
            val holder = arrayOfNulls<ScreenCapturer>(1)
            val capturer = ScreenCapturer(
                this,
                onFrame = { jpeg -> calls?.sendVideoFrame(2, jpeg) },
                onStopped = {
                    // Поздний onStopped старого захвата не должен занулять новый.
                    if (screenCapturer === holder[0]) screenCapturer = null
                    runOnUiThread { refreshCallControls() }
                },
                onAudioFrame = { pcm -> calls?.sendVideoFrame(3, pcm) },
            )
            holder[0] = capturer
            screenCapturer = capturer
            // Android 14+ требует запущенную foreground-службу с типом
            // mediaProjection до создания токена: обновляем типы службы
            // и стартуем захват небольшой задержкой, чтобы система успела.
            pushCallService(projection = true)
            window.decorView.postDelayed({
                if (screenCapturer === capturer && calls?.place != null) {
                    capturer.start(resultCode, data)
                    calls?.setScreenOn(true)
                }
            }, 350)
            refreshCallControls()
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 10) {
            calls?.permission(hasMic())
            refreshCallControls()
        }
        if (code == 12) {
            if (pendingCamera && hasCamera()) startCamera()
            pendingCamera = false
            refreshCallControls()
        }
        if (code == 13) calls?.refreshAudioRoute()
    }

    internal fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    internal fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun horizontal() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

    /** Глобальная геометрия: квадратные углы вместо скруглённых. */
    internal fun corner(radius: Int, keepRound: Boolean = false): Int =
        if (keepRound || !prefs.getBoolean("squareGeometry", false)) radius else 0

    internal fun shape(fill: Int, radius: Int, border: Int = 0, keepRound: Boolean = false) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(corner(radius, keepRound)).toFloat()
        if (border != 0) setStroke(dp(1), border)
    }

    internal fun touch(fill: Int, radius: Int, border: Int = 0, keepRound: Boolean = false) = RippleDrawable(
        ColorStateList.valueOf(0x30ffffff),
        shape(fill, radius, border, keepRound),
        shape(Color.WHITE, radius, keepRound = keepRound),
    )

    internal fun text(value: String, size: Int = 16, ink: Int = BelkaStyle.ink, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            // Единый системный шрифт (sans). null + NORMAL сохраняет emoji-цепочку.
        }

    /** Важные красные кнопки: тёмный фон и белый текст — читаемо в любой теме. */
    internal fun styleDangerButton(view: android.widget.Button) {
        view.background = shape(
            BelkaStyle.dangerSurface, BelkaStyle.RADIUS,
            BelkaStyle.mix(BelkaStyle.danger, BelkaStyle.outline, .5f),
        )
        view.setTextColor(android.graphics.Color.WHITE)
    }

    internal fun belkaCheckBox(label: String, checked: Boolean = false, onChange: ((Boolean) -> Unit)? = null): CheckBox = CheckBox(this).apply {
        text = label
        setTextColor(BelkaStyle.ink)
        textSize = 14f
        includeFontPadding = false
        isChecked = checked
        setButtonDrawable(null)
        compoundDrawablePadding = dp(10)
        fun redraw(value: Boolean) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                BelkaStyle.checkDrawable(value, accent, dp(20)), null, null, null,
            )
        }
        redraw(checked)
        setOnCheckedChangeListener { _, value -> redraw(value); onChange?.invoke(value) }
    }

    internal fun CheckBox.onBelkaChecked(action: (Boolean) -> Unit) {
        setOnCheckedChangeListener { _, value ->
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                BelkaStyle.checkDrawable(value, accent, dp(20)), null, null, null,
            )
            action(value)
        }
    }

    internal fun TextView.limitLine() {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    internal fun input(label: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        hint = label
        inputType = type
        textSize = 15f
        setTextColor(BelkaStyle.ink)
        setHintTextColor(BelkaStyle.muted)
        background = shape(BelkaStyle.background, BelkaStyle.RADIUS, BelkaStyle.outline)
        setOnFocusChangeListener { _, focused ->
            background = shape(BelkaStyle.background, BelkaStyle.RADIUS, if (focused) accent else BelkaStyle.outline)
        }
        minHeight = dp(48)
        setPadding(dp(13), dp(9), dp(13), dp(9))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    internal fun button(label: String, primary: Boolean = false, icon: BelkaIcon? = null, action: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            stateListAnimator = null
            // Светлая нейтральная поверхность с лёгким акцентом — не серый «кирпич».
            val fill = accent
            val foreground = onColor(fill)
            val disabledFill = BelkaStyle.mix(fill, BelkaStyle.surface, .55f)
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(BelkaStyle.mix(foreground, fill, .50f), foreground),
            ))
            val bg = shape(fill, corner(BelkaStyle.RADIUS), if (primary) 0 else BelkaStyle.outline)
            bg.setColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(disabledFill, fill),
            ))
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x1f000000), bg,
                shape(Color.WHITE, corner(BelkaStyle.RADIUS)),
            )
            includeFontPadding = false
            icon?.let { setCompoundDrawablesRelativeWithIntrinsicBounds(it.drawable(foreground, dp(18)), null, null, null) }
            compoundDrawablePadding = dp(8)
            minimumHeight = 0
            minHeight = dp(48)
            minimumWidth = 0
            minWidth = 0
            setPadding(dp(13), dp(7), dp(13), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) }
            setOnClickListener { action() }
        }

    internal fun onColor(color: Int) = if (Color.luminance(color) < .179f) Color.WHITE else Color.BLACK

    internal fun iconButton(icon: BelkaIcon, label: String, primary: Boolean = false, action: () -> Unit) =
        button("", primary, action = action).apply {
            contentDescription = label
            tooltipText = label
            setPadding(0, 0, 0, 0)
            width = dp(48)
            foreground = icon.drawable(onColor(BelkaStyle.mix(BelkaStyle.ink, accent, .10f)), dp(21))
            foregroundGravity = Gravity.CENTER
            // Иконки в шапке не должны слипаться: между «+» и «позвонить»
            // остаётся видимый зазор даже на узком экране.
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) }
        }

    internal fun fullWidth(container: LinearLayout, view: View) {
        container.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    internal fun card() = vertical().apply {
        background = shape(BelkaStyle.surface, BelkaStyle.RADIUS, BelkaStyle.outline)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    internal fun sectionLabel(label: String) = text(label, 12, BelkaStyle.muted, bold = true).apply {
        letterSpacing = .055f
        setPadding(0, 0, 0, dp(8))
    }

    internal fun settingsCard(container: LinearLayout, title: String) = card().apply {
        addView(sectionLabel(title))
        container.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    internal fun dock() = horizontal().apply {
        background = shape(BelkaStyle.surface, BelkaStyle.RADIUS)
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }

    internal fun divider() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        setBackgroundColor(BelkaStyle.outline)
    }

    internal fun navigation(selected: String) = vertical().apply {
        addView(divider())
        val row = dock().apply { setPadding(dp(6), dp(4), dp(6), dp(4)) }
        val tabs = listOf(L10n.t(R.string.belka_str_040) to BelkaIcon.CHAT, L10n.t(R.string.belka_str_082) to BelkaIcon.FRIENDS,
            L10n.t(R.string.belka_str_094) to BelkaIcon.SERVERS, L10n.t(R.string.belka_str_259) to BelkaIcon.SETTINGS)
        for ((tab, icon) in tabs) {
            val active = tab == selected
            val control = button(tab) {
                if (!active && tab == L10n.t(R.string.belka_str_259)) show(Page.Settings, true)
                else if (!active) { history.clear(); show(Page.Directory(tab)) }
            }.apply {
                val ink = if (active) onColor(accent) else BelkaStyle.muted
                background = touch(if (active) accent else Color.TRANSPARENT, BelkaStyle.RADIUS)
                setTextColor(ink)
                includeFontPadding = false
                setCompoundDrawablesWithIntrinsicBounds(null, icon.drawable(ink, dp(20)), null, null)
                compoundDrawablePadding = dp(3)
                textSize = 12f
                setPadding(dp(2), dp(6), dp(2), dp(6))
                isSelected = active
            }
            row.addView(control, LinearLayout.LayoutParams(0, -1, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        addView(row)
    }

    internal fun avatar(name: String, emoji: String, icon: BelkaIcon, size: Int, initial: Boolean = false): View {
        val mark = emoji.trim().ifEmpty {
            if (initial) name.trim().takeIf(String::isNotEmpty)?.let {
                String(Character.toChars(it.codePointAt(0))).uppercase()
            }.orEmpty() else ""
        }
        return text(mark, if (size >= 56) 24 else 20).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = shape(BelkaStyle.raised, if (initial) size / 2 else 12, BelkaStyle.outline)
            if (mark.isEmpty()) {
                foreground = icon.drawable(BelkaStyle.muted, dp(21))
                foregroundGravity = Gravity.CENTER
            }
        }
    }

    internal fun networkChip() = text((connection?.network ?: network).label, 12, BelkaStyle.ink, bold = true).apply {
        background = shape(BelkaStyle.raised, BelkaStyle.RADIUS, BelkaStyle.outline)
        setPadding(dp(9), dp(5), dp(9), dp(5))
    }

    internal fun header(content: LinearLayout, title: String, back: Boolean = false, subtitle: String = ""): LinearLayout {
        val row = horizontal().apply {
            setBackgroundColor(BelkaStyle.surface)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minimumHeight = dp(66)
        }
        if (back) row.addView(iconButton(BelkaIcon.BACK, L10n.t(R.string.belka_str_364), action = ::goBack))
        else row.addView(avatar(title, "", BelkaIcon.CHAT, 42))
        row.addView(vertical().apply {
            setPadding(dp(10), 0, dp(8), 0)
            addView(text(title, 20, bold = true).apply { limitLine(); isAccessibilityHeading = true })
            if (subtitle.isNotBlank()) addView(text(subtitle, 12, BelkaStyle.muted).apply { limitLine() })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(row)
        content.addView(divider())
        return row
    }

    internal fun brand(container: LinearLayout, title: String, detail: String) {
        // Как на сайте: логотип по центру сверху, под ним заголовок и подпись.
        val column = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        column.addView(text(title, if (title == "Belka") 30 else 21, bold = true).apply {
            isAccessibilityHeading = true
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        if (detail.isNotEmpty()) column.addView(text(detail, 14, BelkaStyle.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(2), dp(16), 0)
        })
        container.addView(column, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })
    }

    internal fun authScreen(panel: View) = ScrollView(this).apply {
        isFillViewport = true
        clipToPadding = false
        val stage = object : FrameLayout(this@NativeActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                panel.layoutParams.width = (MeasureSpec.getSize(widthMeasureSpec) - dp(36)).coerceIn(0, dp(440))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            isFocusableInTouchMode = true
            setPadding(dp(18), dp(20), dp(18), dp(20))
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            requestFocus()
        }
        addView(stage)
    }

    internal fun center(title: String, detail: String = "", vararg actions: Pair<String, () -> Unit>) {
        val content = card()
        brand(content, title, detail)
        actions.forEachIndexed { index, (label, action) ->
            fullWidth(content, button(label, primary = index == 0, action = action))
        }
        frame(authScreen(content))
    }

    internal fun frame(content: View, footer: View? = null, returnSpace: View? = null) {
        val frame = FrameLayout(this).apply { setBackgroundColor(BelkaStyle.background) }
        if (Build.VERSION.SDK_INT >= 30) frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        frame.addView(content, FrameLayout.LayoutParams(-1, -1))
        returnButton = if (identity != null && page != Page.Call) button(
            L10n.t(R.string.belka_str_365), primary = true, icon = BelkaIcon.PHONE,
        ) { show(Page.Call, true) }.apply {
            contentDescription = L10n.t(R.string.belka_str_365)
            elevation = dp(6).toFloat()
            tag = returnSpace
            val position = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(14)
                bottomMargin = dp(10)
            }
            frame.addView(this, position)
            if (footer != null) footer.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val margin = bottom - top + dp(10)
                if (position.bottomMargin != margin) {
                    position.bottomMargin = margin
                    layoutParams = position
                }
            }
        } else null
        setContentView(frame)
        refreshCallControls()
    }

    internal fun list(content: LinearLayout, placeholder: String): ListView {
        val box = FrameLayout(this)
        val empty = text(placeholder, 15, BelkaStyle.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(26), 0, dp(26), 0)
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        val list = ListView(this).apply {
            divider = null
            setPadding(dp(16), dp(4), dp(16), dp(10))
            clipToPadding = false
            selector = touch(Color.TRANSPARENT, 14)
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        box.addView(list, FrameLayout.LayoutParams(-1, -1))
        box.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        list.emptyView = empty
        content.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        return list
    }

    internal fun rows(view: ListView, labels: List<DirectoryRow>, empty: String, onTap: (Int) -> Unit) {
        (view.emptyView as TextView).text = empty
        val existing = view.adapter as? ArrayAdapter<DirectoryRow>
        if (existing == null) {
            view.adapter = object : ArrayAdapter<DirectoryRow>(this, android.R.layout.simple_list_item_1, labels) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    ((convertView as? DirectoryTile) ?: DirectoryTile()).apply { bind(requireNotNull(getItem(position))) }
            }
        } else {
            existing.setNotifyOnChange(false)
            existing.clear()
            existing.addAll(labels)
            existing.notifyDataSetChanged()
        }
        view.onItemClickListener = AdapterView.OnItemClickListener { _, _, index, _ -> onTap(index) }
    }

    internal inner class DirectoryTile : FrameLayout(this@NativeActivity) {
        private val row = horizontal().apply {
            background = shape(BelkaStyle.surface, BelkaStyle.RADIUS, BelkaStyle.outline)
            setPadding(dp(10), dp(10), dp(11), dp(10))
            minimumHeight = dp(66)
        }
        private val title = text("", 16, bold = true).apply { limitLine() }
        private val detail = text("", 13, BelkaStyle.muted).apply { limitLine() }
        private val unread = text("", 12, onColor(accent), bold = true).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = shape(accent, BelkaStyle.RADIUS)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        private var avatarView: View? = null

        init {
            setPadding(0, 0, 0, dp(6))
            row.addView(vertical().apply {
                setPadding(dp(11), 0, dp(6), 0)
                addView(title)
                addView(detail)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(unread, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
            row.addView(View(context).apply {
                foreground = BelkaIcon.NEXT.drawable(BelkaStyle.muted, dp(18))
                foregroundGravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            addView(row, LayoutParams(-1, -2))
        }

        fun bind(item: DirectoryRow) {
            // Раньше по childCount удалялся контейнер с текстом — строки
            // становились пустыми. Удаляем только предыдущий аватар.
            avatarView?.let(row::removeView)
            avatarView = avatar(item.title, item.avatar, item.icon, 42,
                initial = item.avatar.isBlank()).also { row.addView(it, 0) }
            title.text = item.title
            title.setTextColor(item.titleColor)
            detail.text = item.detail
            unread.visibility = if (item.unread > 0) View.VISIBLE else View.GONE
            unread.text = if (item.unread > 99) "99+" else item.unread.toString()
        }
    }

    internal inner class MessageBubble : FrameLayout(this@NativeActivity) {
        // Аватарка — отдельный микробаббл рядом с сообщением: справа у меня,
        // слева у собеседника. Время — внутри самого бабла, как в SMS.
        private val authorAvatar = text("", 16).apply {
            gravity = Gravity.CENTER
            background = shape(BelkaStyle.raised, corner(BelkaStyle.RADIUS), BelkaStyle.outline)
            setPadding(0, 0, 0, 0)
        }
        private val timeView = text("", 9, BelkaStyle.muted).apply {
            gravity = Gravity.END
            setPadding(dp(12), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        }
        private val message = text("", 15).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        private val replyQuote = text("", 12, BelkaStyle.muted).apply {
            setPadding(dp(8), dp(3), dp(8), dp(4))
        }
        private val callIcon = android.widget.ImageView(this@NativeActivity).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        private val callTitle = text("", 14, bold = true)
        private val callSubtitle = text("", 12, BelkaStyle.muted)
        private val callTime = text("", 10, BelkaStyle.muted)
        private val callCard = horizontal().apply {
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(callIcon, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(10) })
            addView(vertical().apply {
                addView(callTitle)
                addView(callSubtitle)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(callTime, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP
                marginStart = dp(8)
            })
        }
        private val inviteButton = button(L10n.t(R.string.belka_str_join_server)) {}.apply {
            visibility = View.GONE
        }
        private val fileTitle = text("", 14, bold = true)
        private val fileWarn = text(
            L10n.t(R.string.belka_str_366),
            11, BelkaStyle.danger,
        )
        private val fileOpen = button(L10n.t(R.string.belka_str_367)) {}
        private val fileDownload = button(L10n.t(R.string.belka_str_368)) {}
        private val fileCard = vertical().apply {
            visibility = View.GONE
            setPadding(dp(12), dp(2), dp(12), dp(10))
            addView(fileTitle)
            addView(fileWarn.apply { setPadding(0, dp(4), 0, dp(6)) })
            val row = horizontal()
            row.addView(fileOpen, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(3), 0) })
            row.addView(fileDownload, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, 0, 0) })
            addView(row)
        }
        private val voicePlay = button("") {}.apply {
            foreground = BelkaIcon.PLAY.drawable(BelkaStyle.ink, dp(20))
            foregroundGravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            minimumWidth = 0; minWidth = 0
            minimumHeight = dp(48); minHeight = dp(48)
        }
        private val voiceLabel = text("", 13, BelkaStyle.muted)
        private val voiceRow = horizontal().apply {
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(voicePlay, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })
            addView(voiceLabel)
        }
        private val reactionRow = horizontal().apply {
            visibility = View.GONE
            setPadding(dp(9), dp(8), dp(9), dp(4))
        }
        private val content = vertical().apply {
            addView(callCard)
            addView(replyQuote); addView(message); addView(inviteButton)
            addView(voiceRow); addView(fileCard); addView(reactionRow); addView(timeView)
        }
        private val bubble = horizontal().apply {
            gravity = Gravity.START
            addView(content)
        }
        // Ник над баблом, как на сайте. В стопке скрывается вместе с аватаркой.
        private val authorName = text("", 12, BelkaStyle.muted, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(6), dp(2))
        }
        private val body = vertical().apply {
            addView(authorName)
            addView(bubble)
        }
        private val alignment = LayoutParams(-2, -2)

        init {
            setPadding(0, dp(5), 0, dp(5))
            bubble.addView(authorAvatar, 0, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(8)
            })
            addView(body, alignment)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Все дочерние элементы бабла обязаны влезать в экран: раньше
            // длинная ссылка/имя файла растягивала карточку за края чата.
            val available = MeasureSpec.getSize(widthMeasureSpec)
            val max = (available * .84f).toInt().minus(dp(58)).coerceAtLeast(dp(140)).coerceAtMost(dp(520))
            listOf(message, replyQuote, fileTitle, fileWarn, voiceLabel, timeView, authorName,
                callTitle, callSubtitle, callTime).forEach { view ->
                view.maxWidth = max
                view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED)
                view.isSingleLine = false
            }
            listOf(content, fileCard, voiceRow, reactionRow, callCard).forEach { view ->
                view.layoutParams?.width = max
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun bindSystemCall(item: ChatMessage, edge: Int) {
            alignment.gravity = Gravity.START
            bubble.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            bubble.removeAllViews()
            authorAvatar.visibility = View.GONE
            authorName.visibility = View.GONE
            replyQuote.visibility = View.GONE
            message.visibility = View.GONE
            inviteButton.visibility = View.GONE
            voiceRow.visibility = View.GONE
            fileCard.visibility = View.GONE
            reactionRow.visibility = View.GONE
            timeView.visibility = View.GONE
            content.background = null
            val missed = item.systemStatus == "missed"
            val mine = item.systemCallerId == identity?.id
            val title = when {
                missed && item.systemGroup -> L10n.t(R.string.belka_str_call_missed_group)
                missed -> if (mine) L10n.t(R.string.belka_str_call_no_answer) else L10n.t(R.string.belka_str_call_missed)
                item.systemGroup -> L10n.t(R.string.belka_str_call_ended_group)
                else -> L10n.t(R.string.belka_str_call_ended)
            }
            val tint = if (missed) BelkaStyle.danger else accent
            val fill = if (missed) BelkaStyle.mix(BelkaStyle.surface, BelkaStyle.dangerSurface, .40f)
            else BelkaStyle.mix(BelkaStyle.surface, accent, .08f)
            val border = if (missed) BelkaStyle.mix(BelkaStyle.outline, BelkaStyle.danger, .38f)
            else BelkaStyle.mix(BelkaStyle.outline, accent, .32f)
            callCard.background = shape(fill, 14, border)
            callIcon.background = shape(BelkaStyle.mix(BelkaStyle.surface, tint, .14f), 12)
            callIcon.setImageDrawable(BelkaIcon.PHONE.drawable(tint, dp(20)))
            callTitle.text = title
            val subtitle = if (missed) {
                if (!mine) item.systemCallerName else ""
            } else fmtCallDuration(item.systemDuration)
            callSubtitle.text = subtitle
            callSubtitle.visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE
            callTime.text = if (item.timestamp > 0) bubbleTimeFormat.format(Date(item.timestamp * 1000)) else ""
            callTime.visibility = if (callTime.text.isBlank()) View.GONE else View.VISIBLE
            callCard.visibility = View.VISIBLE
            bubble.addView(content)
            setOnLongClickListener(null)
            content.setOnLongClickListener(null)
            message.setOnLongClickListener(null)
            setPadding(0, dp(5), 0, dp(2))
        }

        fun bind(item: ChatMessage, position: Int) {
            val edge = if (item.own) Gravity.END else Gravity.START
            // Жёсткие углы «съедают» часть зазора — добавляем пару dp.
            val squareGap = if (prefs.getBoolean("squareGeometry", false)) dp(2) else 0
            if (item.systemStatus != null) {
                bindSystemCall(item, edge)
                return
            }
            callCard.visibility = View.GONE
            alignment.gravity = edge
            // Аватарка центрируется по вертикали бабла, а не прилипает к краю.
            bubble.gravity = edge or Gravity.CENTER_VERTICAL
            // Порядок: у своих — бабл слева, аватарка справа; у чужих — наоборот.
            bubble.removeAllViews()
            val avatarParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (item.own) marginStart = dp(8) + squareGap else marginEnd = dp(8) + squareGap
            }
            if (item.own) { bubble.addView(content); bubble.addView(authorAvatar, avatarParams) }
            else { bubble.addView(authorAvatar, avatarParams); bubble.addView(content) }
            val previous = if (position > 0) messageAdapter?.getItem(position - 1) else null
            // Стопка — любые подряд сообщения одного автора, без привязки к минуте.
            val grouped = previous != null && previous.userId == item.userId && item.userId > 0 &&
                item.replyToId == null && previous.replyToId == null
            val showAuthor = !grouped && item.author.isNotBlank()
            authorAvatar.visibility = if (showAuthor) View.VISIBLE else View.INVISIBLE
            authorName.visibility = if (showAuthor) View.VISIBLE else View.GONE
            if (showAuthor) {
                val emoji = item.authorEmoji.trim()
                authorAvatar.text = emoji.ifBlank { item.author.take(1).uppercase() }
                authorName.text = item.author
                authorName.gravity = edge
                authorName.setTextColor(item.authorColor)
            }
            // Дата рядом со временем внутри бабла: 18.12.26 10:12
            timeView.text = if (item.timestamp > 0)
                bubbleTimeFormat.format(Date(item.timestamp * 1000)) else ""
            // Время — в каждом бабле, как на сайте (без правила «раз в минуту»).
            timeView.visibility = if (item.timestamp > 0) View.VISIBLE else View.GONE
            setPadding(0, if (grouped) dp(1) else dp(5), 0, dp(1))
            replyQuote.text = item.replyPreview.orEmpty()
            replyQuote.visibility = if (item.replyPreview == null) View.GONE else View.VISIBLE
            replyQuote.isClickable = item.replyToId != null
            replyQuote.setOnClickListener { _ ->
                item.replyToId?.let(::scrollToMessage)
            }
            message.text = item.body
            val inviteCode = inviteCodeRegex.find(item.body)?.groupValues?.getOrNull(1)
            if (inviteCode != null) {
                message.visibility = View.GONE
                inviteButton.visibility = View.VISIBLE
                inviteButton.text = L10n.t(R.string.belka_str_join_server)
                inviteButton.setOnClickListener { joinByCode(inviteCode) }
            } else {
                inviteButton.visibility = View.GONE
                message.visibility = View.VISIBLE
            }
            // Долгое нажатие: копировать текст (любого сообщения), удалить — своё/админ.
            val onLongMessage: (View) -> Boolean = { _ ->
                val actions = mutableListOf<Pair<String, () -> Unit>>()
                val body = item.body.trim()
                if (item.id > 0 && !body.startsWith("{\"belka-voice\"") && !body.startsWith("📎")) {
                    actions += L10n.t(R.string.belka_str_reply) to {
                        replyTarget = item
                        replyBannerView?.text = "↪ ${item.author}: ${item.body.take(120)}"
                        replyBannerContainer?.visibility = View.VISIBLE
                        messageView?.post { messageView?.setSelection(messageAdapter?.count?.minus(1) ?: 0) }
                    }
                }
                if (!body.startsWith("{\"belka-voice\"") && !body.startsWith("📎")) {
                    actions += L10n.t(R.string.belka_str_copy) to {
                        val cm = getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("Belka", item.body))
                        toast(L10n.t(R.string.belka_str_copied))
                    }
                    if (item.id > 0) actions += L10n.t(R.string.belka_str_react) to {
                        val emojis = arrayOf("👍", "👎", "❤️", "😂", "😮", "😢", "🙏", "🔥", "👏", "🤔")
                        // Одна реакция за выбор: после отправки меню закрывается.
                        alertBuilder()
                            .setTitle(L10n.t(R.string.belka_str_react))
                            .setItems(emojis) { _, selected ->
                                request({
                                    it.post(
                                        "/conversations/${(page as? Page.Chat)?.place?.id}/messages/${item.id}/reactions",
                                        obj("emoji" to emojis[selected]),
                                    )
                                }, onError = { error -> toast(error.message) }) {
                                    reloadChat()
                                }
                            }
                            .setNegativeButton(L10n.t(R.string.belka_str_051), null)
                            .showOverChat()
                    }
                }
                if (item.id > 0 && (item.own || isAdmin)) {
                    actions += L10n.t(R.string.belka_str_215) to { confirmDeleteMessage(item) }
                }
                // Отправитель может отозвать голосовое: сервер удалит и файл,
                // и строку голосового, и само сообщение.
                if (item.own) parseVoiceMarker(item.body)?.let { (voiceId, _) ->
                    actions += L10n.t(R.string.belka_str_cancel_voice) to {
                        confirmDialog(L10n.t(R.string.belka_str_cancel_voice), L10n.t(R.string.belka_str_cancel_voice_q)) {
                            request({ it.delete("/voice-messages/$voiceId") }) { reloadChat() }
                        }
                    }
                }
                if (actions.isNotEmpty()) {
                    alertBuilder()
                        .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
                        .setNegativeButton(L10n.t(R.string.belka_str_051), null)
                        .showOverChat()
                }
                true
            }
            content.setOnLongClickListener(onLongMessage)
            setOnLongClickListener(onLongMessage)
            message.setOnLongClickListener(onLongMessage)
            voicePlay.setOnLongClickListener(onLongMessage)
            fileOpen.setOnLongClickListener(onLongMessage)
            fileDownload.setOnLongClickListener(onLongMessage)
            reactionRow.removeAllViews()
            reactionRow.setPadding(dp(9) + squareGap, dp(8) + squareGap, dp(9) + squareGap, dp(4))
            if (item.reactions.isNotEmpty()) {
                reactionRow.visibility = View.VISIBLE
                item.reactions.forEach { reaction ->
                    val emoji = reaction.optString("emoji")
                    val chip = button("$emoji ${reaction.optInt("count")}", primary = reaction.optBoolean("mine")) {
                        request({ it.post(
                            "/conversations/${(page as? Page.Chat)?.place?.id}/messages/${item.id}/reactions",
                            obj("emoji" to emoji),
                        ) }) { reloadChat() }
                    }
                    reactionRow.addView(chip, LinearLayout.LayoutParams(-2, dp(34)).apply {
                        setMargins(dp(3), 0, dp(3), 0)
                    })
                }
            } else reactionRow.visibility = View.GONE
            val fileCardData = FileShare.card(item.body)
            if (fileCardData != null && inviteCode == null) message.visibility = View.GONE
            val voice = parseVoiceMarker(item.body)
            if (voice == null) {
                voiceRow.visibility = View.GONE
                voicePlay.tag?.let { voiceButtons.remove(it as? Long ?: -1L) }
                voicePlay.tag = null
                voicePlay.isEnabled = true
                message.visibility = if (inviteCode != null) View.GONE else View.VISIBLE
            } else {
                val (voiceId, voiceDur) = voice
                message.visibility = View.GONE
                fileCard.visibility = View.GONE
                voiceRow.visibility = View.VISIBLE
                val played = !item.own && listenedVoices.contains(voiceId) && !voiceCache.containsKey(voiceId)
                val playingNow = voicePlayingId == voiceId && voicePrepared
                voiceLabel.text = fmtVoiceDur(voiceDur) + if (played) L10n.t(R.string.belka_str_369) else ""
                voicePlay.setVoiceState(playingNow, played)
                voicePlay.isEnabled = !played
                // Tag = id голосового: колбэки плеера сверяются с ним, чтобы не
                // трогать кнопку, которую ListView уже переиспользовал под другое сообщение.
                voicePlay.tag = voiceId
                voiceButtons[voiceId] = voicePlay
                voicePlay.setOnClickListener { playVoiceMessage(voiceId, item, voicePlay) }
                if (played) {
                    // дальше card-логика ниже не нужна для голосовых
                    content.background = shape(
                        if (item.own) BelkaStyle.mix(BelkaStyle.surface, accent, .12f) else BelkaStyle.surface,
                        14, if (item.own) BelkaStyle.mix(BelkaStyle.outline, accent, .34f) else BelkaStyle.outline,
                    )
                    return
                }
            }
            val card = fileCardData
            if (card == null) {
                fileCard.visibility = View.GONE
            } else {
                fileCard.visibility = View.VISIBLE
                fileTitle.text = if (card.sizeText.isNotBlank()) "📎 ${card.name} (${card.sizeText})" else "📎 ${card.name}"
                fileTitle.setTextColor(BelkaStyle.ink)
                fileOpen.visibility = if (card.previewable) View.VISIBLE else View.GONE
                fileOpen.setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.url))) }
                        .onFailure { toast(L10n.t(R.string.belka_str_370)) }
                }
                fileDownload.setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.url))) }
                        .onFailure { toast(L10n.t(R.string.belka_str_371)) }
                }
            }
            content.background = shape(
                if (item.own) BelkaStyle.mix(BelkaStyle.surface, accent, .12f) else BelkaStyle.surface,
                14, if (item.own) BelkaStyle.mix(BelkaStyle.outline, accent, .34f) else BelkaStyle.outline,
            )
        }
    }

    internal fun participantTile(
        name: String, emoji: String, state: String, muted: Boolean,
        ink: Int = BelkaStyle.ink, userId: Long = 0, speaking: Boolean = false,
    ) = horizontal().apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = touch(
            BelkaStyle.surface, 14,
            if (speaking) accent else BelkaStyle.outline,
        )
        addView(avatar(name, emoji, BelkaIcon.FRIENDS, 44, initial = true))
        addView(vertical().apply {
            setPadding(dp(12), 0, 0, 0)
            addView(text(name, 15, ink, bold = true).apply { limitLine() })
            addView(text(state, 12, if (muted) BelkaStyle.danger else BelkaStyle.muted).apply { limitLine() })
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    /**
     * Плейт участника: размер под аспект его кадра (ландшафт — широкий,
     * вертикальная камера с телефона — узкий по центру), тап разворачивает
     * в фокус, повторный тап сворачивает обратно.
     */
    internal fun plateView(userId: Long, name: String, kind: Int, speaking: Boolean = false): View {
        val key = userId * 10 + kind
        val frame = latestFrames[key]
        val focused = expandedUserId == userId && expandedKind == kind
        val maxPlateHeight = if (focused) 430 else 200
        val screenW = resources.displayMetrics.widthPixels / resources.displayMetrics.density - if (focused) 8f else 20f
        val (plateW, plateH) = if (frame != null && frame.width > 0 && frame.height > 0) {
            val aspect = frame.width.toFloat() / frame.height
            if (aspect >= 1f) {
                screenW.toInt() to (screenW / aspect).toInt().coerceIn(84, maxPlateHeight)
            } else {
                (maxPlateHeight * aspect).toInt().coerceIn(84, maxPlateHeight) to maxPlateHeight
            }
        } else 160 to 120
        val plate = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(plateW), dp(plateH)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
            if (focused || speaking) {
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRect(0, 0, view.width, view.height)
                    }
                }
                foreground = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(0x00000000)
                    setStroke(dp(3), accent)
                }
            }
            setOnClickListener {
                // Повторный клик по сфокусированному плейту — свернуть обратно.
                if (focused) {
                    expandedUserId = null
                } else {
                    expandedUserId = userId
                    expandedKind = kind
                }
                refreshCallControls()
            }
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        frame?.let { image.setImageBitmap(it) }
        videoViews[key] = image
        plate.addView(image)
        val chip = text(name + if (kind == 2) L10n.t(R.string.belka_str_372) else "", 11, BelkaStyle.ink, bold = true).apply {
            setBackgroundColor(0x99000000.toInt())
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        plate.addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(6), 0, 0, dp(6))
        })
        return plate
    }

    internal fun callControl(button: Button, icon: BelkaIcon, description: String, danger: Boolean, crossed: Boolean = false, active: Boolean = false) {
        // Кнопки звонка — иконки без текста, как тулбар на сайте.
        val ink = when {
            active -> onColor(accent)
            danger -> BelkaStyle.danger
            else -> BelkaStyle.ink
        }
        button.apply {
            text = ""
            contentDescription = description
            tooltipText = description
            setTextColor(ink)
            background = touch(
                when {
                    active -> accent
                    danger -> BelkaStyle.dangerSurface
                    else -> BelkaStyle.raised
                }, 28, BelkaStyle.outline,
            )
            foreground = icon.drawable(ink, dp(24), crossed)
            foregroundGravity = Gravity.CENTER
            // Квадратный box: одинаковое расстояние от иконки до всех углов
            // и в скруглённой, и в квадратной геометрии.
            minimumWidth = 0; minWidth = 0
            minimumHeight = 0; minHeight = 0
            setPadding(0, 0, 0, 0)
            // Не перезаписываем отступы, заданные при создании дока:
            // иначе только «труба» сохраняла зазор, остальные кнопки липли.
            val lp = layoutParams as? LinearLayout.LayoutParams
            if (lp == null || lp.width != dp(52) || lp.height != dp(52)) {
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { setMargins(dp(6), 0, dp(6), 0) }
            }
        }
    }

    internal fun dialogBody(field: EditText) = vertical().apply {
        setPadding(dp(18), dp(8), dp(18), 0)
        addView(field)
    }

    internal fun prompt(label: String, onSave: (String) -> Unit) {
        val field = input(label)
        alertBuilder().setTitle(label).setView(dialogBody(field))
            .setPositiveButton(L10n.t(R.string.belka_str_180)) { _, _ -> field.text.toString().trim().takeIf(String::isNotEmpty)?.let(onSave) }
            .setNegativeButton(L10n.t(R.string.belka_str_051), null).showThemed()
    }
    internal fun toast(value: String?) {
        val text = value?.takeIf(String::isNotBlank) ?: return
        val safe = if (text.codePointCount(0, text.length) > 300)
            text.substring(0, text.offsetByCodePoints(0, 300)) else text
        Toast.makeText(this, safe, Toast.LENGTH_SHORT).show()
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Поворот телефона: плейты звонка перестраиваются под новую ширину
        // (ландшафтная демка занимает всю ширину, а не теряется в портрете),
        // разговор/звонок при этом не пересоздаётся (configChanges в манифесте).
        refreshCallControls()
    }

    override fun onResume() {
        super.onResume()
        calls?.refreshAudioRoute()
        calls?.reconnectIfNeeded()
        // Вернулись из системных настроек «установка из неизвестных источников»?
        if (updatePendingInstall) {
            updatePendingInstall = false
            if (packageManager.canRequestPackageInstalls() && updateAvailable()) startUpdateDownload()
        }
    }

    override fun onDestroy() {
        ++serial
        cancelConnect()
        connectWorker.shutdownNow()
        yggWatchdogThread?.interrupt()
        networkCallback?.let { callback -> runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(callback) } }
        networkCallback = null
        attachmentWorker.shutdownNow()
        videoFrames.close()
        stopCamera()
        stopScreen()
        incoming?.dismiss()
        stopRing()
        runCatching { notifPlayer?.release() }
        notifPlayer = null
        runCatching { voiceRecorder?.release() }
        voiceRecorder = null
        runCatching { voicePlayer?.release() }
        voicePlayer = null
        if (!isChangingConfigurations) {
            if (callForeground) stopService(Intent(this, CallService::class.java))
            calls?.close()
            connection?.let { active -> active.cancelRequests(); kotlin.concurrent.thread(name = "belka-close", isDaemon = true) { active.close() } }
        }
        worker.shutdownNow()
        netWorker.shutdownNow()
        super.onDestroy()
    }
}
