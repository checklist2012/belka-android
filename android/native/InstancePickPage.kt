package space.djparkour.belka

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

// Страница выбора инстанса вынесена из NativeActivity без изменения
// поведения: функции — расширения на NativeActivity (как и раньше,
// обращаются к его полям и хелперам через receiver).

internal data class InstanceEntry(val name: String, val url: String, val network: Network)

/** Парсинг instances.json (обе сети) в плоский список с сетью у каждой записи.
 * Формат свободный: объектами {"name","url"} или просто ссылками (строками,
 * можно через запятую) — название тогда подставится по типу сети. */
internal fun NativeActivity.parseInstances(json: JSONObject): List<InstanceEntry> {
    val out = mutableListOf<InstanceEntry>()
    for ((key, net) in listOf("clearnet" to Network.CLEAR, "ygg" to Network.YGG)) {
        val arr = json.optJSONArray(key) ?: continue
        val kindName = L10n.t(if (net == Network.CLEAR) R.string.belka_str_043 else R.string.belka_str_044)
        for (i in 0 until arr.length()) {
            val rows: List<Pair<String, String>> = when (val raw = arr.opt(i)) {
                is String -> raw.split(',').map { kindName to it.trim() }
                is JSONObject -> {
                    val defaultName = L10n.t(R.string.belka_str_main_instance)
                    val suppliedName = raw.optString("name").ifBlank { kindName }
                    raw.optString("url").split(',').mapIndexed { idx, part ->
                        val url = part.trim().trimEnd('/')
                        val isPrimary = url == net.url.trimEnd('/') ||
                            suppliedName.equals("Belka (main)", true)
                        (if (idx == 0 && isPrimary) defaultName else if (idx == 0) suppliedName else kindName) to part.trim()
                    }
                }
                else -> emptyList()
            }
            for ((name, url) in rows) {
                val u = url.trim().trimEnd('/')
                if (u.startsWith("https://")) out.add(InstanceEntry(name, u, net))
            }
        }
    }
    return out
}

/** Сырой JSON списка инстансов по обычному HTTPS (GitHub raw). */
internal fun NativeActivity.fetchInstancesJson(url: String): JSONObject? = runCatching {
    val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    client.newCall(okhttp3.Request.Builder().url(url).get().build()).execute().use { reply ->
        if (reply.isSuccessful) JSONObject(reply.body?.string().orEmpty()) else null
    }
}.getOrNull()

/**
 * Подключаем транспорт выбранной сети (для Ygg — поднимаем ноду и ждём
 * сходимости), НЕ входим в аккаунт: дальше страница выбора инстанса.
 */
internal fun NativeActivity.connectTransport(next: Network) {
    val (url, name) = instanceFor(next)
    connect(next, url, name) { target, usedUrl, _ ->
        transportUrl = usedUrl
        show(NativeActivity.Page.InstancePick(target))
    }
}

internal fun NativeActivity.initialInstanceEntries(): List<InstanceEntry> {
    val byUrl = LinkedHashMap<String, InstanceEntry>()
    fun add(e: InstanceEntry) {
        if (e.url.isNotBlank()) byUrl.putIfAbsent(e.url, e)
    }
    for (net in listOf(Network.CLEAR, Network.YGG)) {
        val (savedUrl, savedName) = instanceFor(net)
        if (savedUrl != net.url) add(InstanceEntry(savedName.ifBlank { L10n.t(R.string.belka_str_042) }, savedUrl, net))
        add(InstanceEntry(L10n.t(R.string.belka_str_main_instance), net.url, net))
    }
    customInstances().forEach { c ->
        runCatching { add(InstanceEntry(c.name, c.url, Network.valueOf(c.network))) }
    }
    return byUrl.values.toList()
}

internal fun NativeActivity.renderInstanceRows(list: LinearLayout, current: Network, entries: List<InstanceEntry>) {
    list.removeAllViews()
    for (net in listOf(current, otherNetwork())) {
        val rows = entries.filter { it.network == net }
        if (rows.isEmpty()) continue
        list.addView(sectionLabel(net.label).apply { setPadding(dp(2), dp(10), 0, dp(6)) })
        for (entry in rows) {
            val cell = vertical().apply {
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = touch(BelkaStyle.raised, 12, BelkaStyle.outline)
                isClickable = true
                isFocusable = true
                setOnClickListener { connect(entry.network, entry.url, entry.name) }
            }
            val title = entry.name + if (entry.url == transportUrl) L10n.t(R.string.belka_str_045) else ""
            cell.addView(text(title, 15, bold = true))
            cell.addView(text(entry.url, 12, BelkaStyle.muted))
            list.addView(cell, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }
    list.addView(button(L10n.t(R.string.belka_str_046)) {
        val field = input(L10n.t(R.string.belka_str_047), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        AlertDialog.Builder(this).setTitle(L10n.t(R.string.belka_str_048)).setView(dialogBody(field))
            .setPositiveButton(L10n.t(R.string.belka_str_049)) { _, _ -> addCustomAndConnect(field.text.toString(), Network.CLEAR) }
            .setNeutralButton(L10n.t(R.string.belka_str_050)) { _, _ -> addCustomAndConnect(field.text.toString(), Network.YGG) }
            .setNegativeButton(L10n.t(R.string.belka_str_051), null).show()
    }.apply { setPadding(0, dp(10), 0, 0) })
}

internal fun NativeActivity.addCustomAndConnect(rawUrl: String, network: Network) {
    val url = rawUrl.trim().trimEnd('/')
    if (!url.startsWith("https://") && !url.startsWith("http://")) {
        toast(L10n.t(R.string.belka_str_052))
        return
    }
    val name = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf(String::isNotBlank) ?: url
    saveCustomInstance(network, name, url)
    connect(network, url, name)
}

/**
 * Страница выбора инстанса после успешного подключения транспорта:
 * обе сети доступны (Ygg-нода уже поднята, Clearnet и так работает).
 * Список: дефолты/свои — сразу; серверный /instances.json через живое
 * соединение и GitHub-список — параллельно с дедлайном 4 с, недоступность
 * внешних источников вход не блокирует. Выбор инстанса без сохранённой
 * сессии открывает логин/регистрацию именно на нём (базы у инстансов разные).
 */
internal fun NativeActivity.instancePickPage(current: Network) {
    val content = vertical()
    val headerRow = header(content, L10n.t(R.string.belka_str_053), true, if (connection != null) L10n.t(R.string.belka_fmt_004, current.label) else L10n.t(R.string.belka_fmt_005, current.label))
    (headerRow.getChildAt(0) as? View)?.setOnClickListener { choose() }
    val list = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(16)) }
    content.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
    frame(content)
    renderInstanceRows(list, current, initialInstanceEntries())
    val api = connection
    worker.execute {
        val byUrl = LinkedHashMap<String, InstanceEntry>()
        initialInstanceEntries().forEach { byUrl[it.url] = it }
        fun merge(rows: List<InstanceEntry>) {
            synchronized(byUrl) { rows.forEach { byUrl.putIfAbsent(it.url, it) } }
        }
        val fetchers = mutableListOf<Thread>()
        // Каждый тип сервера держит свой список в своём репозитории, плюс
        // общий список belka-android — merges по URL без дубликатов.
        for (url in listOf(
            ServerConfig.INSTANCES_GITHUB_URL,
            ServerConfig.CLEARNET_INSTANCES_URL,
            ServerConfig.YGGDRASIL_INSTANCES_URL,
        )) {
            fetchers += kotlin.concurrent.thread(name = "belka-instances") {
                fetchInstancesJson(url)?.let { merge(parseInstances(it)) }
            }
        }
        if (api != null) {
            fetchers += kotlin.concurrent.thread(name = "belka-instances") {
                runCatching { api.get("/instances.json") as? JSONObject }
                    .getOrNull()?.let { merge(parseInstances(it)) }
            }
        }
        val deadlineAt = android.os.SystemClock.elapsedRealtime() + 4_000
        for (workerThread in fetchers) {
            val remaining = deadlineAt - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) break
            workerThread.join(remaining)
        }
        val entries = synchronized(byUrl) { byUrl.values.toList() }
        instanceCache = mapOf(
            Network.CLEAR to entries.filter { it.network == Network.CLEAR }.map { it.name to it.url },
            Network.YGG to entries.filter { it.network == Network.YGG }.map { it.name to it.url },
        )
        runOnUiThread {
            if (!isDestroyed && page == NativeActivity.Page.InstancePick(current)) {
                renderInstanceRows(list, current, entries)
            }
        }
    }
}

