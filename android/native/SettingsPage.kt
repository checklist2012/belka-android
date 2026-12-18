package space.djparkour.belka

import android.app.AlertDialog
import android.graphics.Color
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.text.InputType
import android.content.Intent
import android.net.Uri
import android.widget.EditText
import android.widget.FrameLayout
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

// Страница настроек вынесена из NativeActivity без изменения поведения:
// все функции — расширения на NativeActivity, как и раньше обращаются
// к полям и хелперам activity через receiver.

    fun NativeActivity.langDisplayName(): String {
        val saved = L10n.savedLang(this)
        return if (saved.isEmpty()) L10n.t(R.string.belka_str_lang_system) else L10n.displayName(saved)
    }

    // Смена языка пересоздаёт активити: attachBaseContext заново оборачивает
    // контекст в свежую локаль, а onRetainNonConfigurationInstance сохраняет
    // соединение, профиль, звонки и текущую страницу — транспорт не рвётся.
    // Старый способ с updateConfiguration() копил глобальное состояние и
    // после нескольких переключений показывал английский при русском выборе.
    fun NativeActivity.applyLanguageInPlace() = recreate()

    fun NativeActivity.pickLanguage() {
        val codes = listOf("", "en", "ru", "zh", "hi")
        val labels = codes.map {
            if (it.isEmpty()) L10n.t(R.string.belka_str_lang_system) else L10n.displayName(it)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(L10n.t(R.string.belka_str_lang_name))
            .setSingleChoiceItems(labels, codes.indexOf(L10n.savedLang(this)).coerceAtLeast(0)) { dialog, which ->
                L10n.saveLang(this, codes[which])
                dialog.dismiss()
                applyLanguageInPlace()
            }
            .setNegativeButton(L10n.t(R.string.belka_str_051), null)
            .show()
    }

    fun NativeActivity.settingsPage() {
        val content = vertical()
        header(content, L10n.t(R.string.belka_str_259), true, "Belka").addView(networkChip())
        val groups = vertical().apply { setPadding(dp(16), dp(12), dp(16), dp(10)) }
        val scroll = ScrollView(this).apply { addView(groups); clipToPadding = false }
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val account = settingsCard(groups, L10n.t(R.string.belka_str_260))
        val profile = horizontal()
        profile.addView(avatar(myDisplayName.ifBlank { identity?.username.orEmpty() }, prefs.getString("avatarEmoji", "").orEmpty(), BelkaIcon.FRIENDS, 40))
        profile.addView(text(myDisplayName.ifBlank { identity?.username.orEmpty() }, 17, bold = true).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        account.addView(profile)
        fullWidth(account, button(L10n.t(R.string.belka_str_261), icon = BelkaIcon.FRIENDS) {
            identity?.let { openProfile(it.id) }
        })
        fullWidth(account, button(L10n.t(R.string.belka_str_nickname_change)) {
            prompt(L10n.t(R.string.belka_str_nickname_new)) { nick ->
                request({ it.post("/me/nickname", obj("nickname" to nick)) }) {
                    myDisplayName = nick
                    prefs.edit().putString("myDisplayName", nick).apply()
                    toast(L10n.t(R.string.belka_str_nickname_done))
                    settingsPage()
                }
            }
        })
        fullWidth(account, button(if (totpEnabled) L10n.t(R.string.belka_str_262) else L10n.t(R.string.belka_str_263),
            icon = BelkaIcon.LOCK, action = ::configureTotp))
        val presenceCard = settingsCard(groups, L10n.t(R.string.belka_str_presence_title))
        val presenceOptions = listOf(
            "online" to L10n.t(R.string.belka_str_presence_online),
            "dnd" to L10n.t(R.string.belka_str_presence_dnd),
            "invisible" to L10n.t(R.string.belka_str_presence_invisible),
        )
        var presenceButton: Button? = null
        val statusButton = button(L10n.t(R.string.belka_str_presence_online), icon = BelkaIcon.FRIENDS) {
            AlertDialog.Builder(this)
                .setTitle(L10n.t(R.string.belka_str_presence_title))
                .setItems(presenceOptions.map { it.second }.toTypedArray()) { _, index ->
                    val (status, label) = presenceOptions[index]
                    request({ it.post("/me/presence", obj("status" to status)) }) {
                        presenceButton?.text = label
                        prefs.edit().putString("presenceStatus", status).apply()
                    }
                }.show()
        }
        presenceButton = statusButton
        presenceCard.addView(statusButton, LinearLayout.LayoutParams(-1, -2))
        statusButton.text = presenceOptions.firstOrNull {
            it.first == prefs.getString("presenceStatus", "online")
        }?.second ?: presenceOptions.first().second
        request({ it.get("/me") as JSONObject }) { me ->
            val status = me.optString("presence_status", "online")
            statusButton.text = presenceOptions.firstOrNull { it.first == status }?.second ?: presenceOptions.first().second
            prefs.edit().putString("presenceStatus", status).apply()
            val emoji = me.optString("avatar_emoji")
            if (emoji.isNotBlank() && emoji != prefs.getString("avatarEmoji", "")) {
                prefs.edit().putString("avatarEmoji", emoji).apply()
                profile.removeViewAt(0)
                profile.addView(avatar(me.optString("username"), emoji, BelkaIcon.FRIENDS, 40), 0)
            }
        }

        val appearance = settingsCard(groups, L10n.t(R.string.belka_str_264))
        appearance.addView(text(L10n.t(R.string.belka_str_265), 15))
        val swatches = listOf(L10n.t(R.string.belka_str_266) to Color.WHITE, L10n.t(R.string.belka_str_267) to 0xffc7d2fe.toInt(),
            L10n.t(R.string.belka_str_268) to 0xff7dd3fc.toInt(), L10n.t(R.string.belka_str_269) to 0xff86efac.toInt(),
            L10n.t(R.string.belka_str_270) to 0xfffcd34d.toInt(), L10n.t(R.string.belka_str_271) to 0xffffb4a2.toInt(),
            L10n.t(R.string.belka_str_272) to 0xfff9a8d4.toInt(), L10n.t(R.string.belka_str_273) to 0xffc4b5fd.toInt(),
            L10n.t(R.string.belka_accent_red) to 0xfffca5a5.toInt(),
            L10n.t(R.string.belka_accent_teal) to 0xff5eead4.toInt(),
            L10n.t(R.string.belka_accent_lime) to 0xffbef264.toInt(),
            L10n.t(R.string.belka_accent_orange) to 0xffffb000.toInt())
        for (pair in swatches.chunked(4)) {
            val colors = horizontal()
            for ((label, color) in pair) {
                val holder = FrameLayout(this).apply {
                    contentDescription = L10n.t(R.string.belka_fmt_058, label)
                    isSelected = accent == color
                    isFocusable = true
                    setOnClickListener {
                        val y = scroll.scrollY
                        accent = color
                        prefs.edit().putInt("accent", accent).apply()
                        settingsPage()
                        settingsScroll?.let { updated -> updated.post { updated.scrollTo(0, y) } }
                    }
                }
                val swatch = text(if (accent == color) "✓" else "", 17, onColor(color), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = shape(color, 12, if (accent == color) BelkaStyle.ink else BelkaStyle.outline)
                }
                holder.addView(swatch, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
                colors.addView(holder, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
            appearance.addView(colors)
        }
        // Фон интерфейса: тёмные палитры разных оттенков.
        appearance.addView(text(L10n.t(R.string.belka_str_bg_theme), 15).apply { setPadding(0, dp(2), 0, dp(2)) })
        val themes = listOf(
            L10n.t(R.string.belka_theme_brown), L10n.t(R.string.belka_theme_graphite),
            L10n.t(R.string.belka_theme_blue), L10n.t(R.string.belka_theme_green),
            L10n.t(R.string.belka_theme_plum), L10n.t(R.string.belka_theme_black),
            L10n.t(R.string.belka_theme_violet), L10n.t(R.string.belka_theme_teal),
            L10n.t(R.string.belka_theme_sand), L10n.t(R.string.belka_theme_rose),
            L10n.t(R.string.belka_theme_steel), L10n.t(R.string.belka_theme_charcoal),
        )
        val currentTheme = prefs.getInt("theme", 0)
        themes.chunked(4).forEachIndexed { row, rowThemes ->
            val themeRow = horizontal()
            rowThemes.forEachIndexed { column, label ->
                val index = row * 4 + column
                val palette = BelkaStyle.themeAt(index)
                val selected = currentTheme == index
                val holder = FrameLayout(this).apply {
                    contentDescription = label
                    isSelected = selected
                    isFocusable = true
                    setOnClickListener {
                        val y = scroll.scrollY
                        prefs.edit().putInt("theme", index).apply()
                        BelkaStyle.applyTheme(index)
                        window.statusBarColor = BelkaStyle.background
                        window.navigationBarColor = BelkaStyle.background
                        settingsPage()
                        settingsScroll?.let { updated -> updated.post { updated.scrollTo(0, y) } }
                    }
                    // Яркое кольцо вокруг выбранной темы, а не тусклый серый фон.
                    foreground = shape(android.graphics.Color.TRANSPARENT, 12,
                        if (selected) BelkaStyle.brighter(accent, .25f) else android.graphics.Color.TRANSPARENT)
                }
                val sample = text(if (selected) "✓" else "", 15, bold = true).apply {
                    gravity = Gravity.CENTER
                    setTextColor(if (selected) BelkaStyle.ink else BelkaStyle.muted)
                    background = shape(
                        if (selected) BelkaStyle.brighter(palette.surface, .22f) else palette.surface,
                        10, if (selected) BelkaStyle.ink else BelkaStyle.outline,
                    )
                }
                holder.addView(sample, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
                themeRow.addView(holder, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
            appearance.addView(themeRow)
        }

        fullWidth(appearance, soundToggleRow(L10n.t(R.string.belka_str_geometry), prefs.getBoolean("squareGeometry", false)) { checked ->
            prefs.edit().putBoolean("squareGeometry", checked).apply()
            settingsPage()
            settingsScroll?.let { updated -> updated.post { updated.scrollTo(0, scroll.scrollY) } }
        })

        fullWidth(appearance, button(L10n.t(R.string.belka_str_lang_current, langDisplayName()), icon = BelkaIcon.SETTINGS) {
            pickLanguage()
        })

        if (isAdmin) {
            val limitsCard = settingsCard(groups, L10n.t(R.string.belka_adm_title))
            var limitsState: JSONObject? = null
            val limitButtons = mutableListOf<Pair<Button, String>>()
            fun limitRow(labelId: Int, field: String) {
                val fallback = if (field == "voice_message_limit") 10L else -1L
                var rowButtonHolder: Button? = null
                val rowButton = button(L10n.t(labelId) + ": " + (limitsState?.optLong(field, fallback)?.takeIf { it >= 0 }?.toString() ?: "…")) {
                    val input = EditText(this).apply {
                        setText((limitsState?.optLong(field, fallback) ?: fallback).toString())
                        inputType = InputType.TYPE_CLASS_NUMBER
                    }
                    AlertDialog.Builder(this).setTitle(L10n.t(labelId)).setView(input)
                        .setPositiveButton(L10n.t(R.string.belka_adm_save)) { _, _ ->
                            val value = input.text.toString().toLongOrNull() ?: return@setPositiveButton
                            val body = limitsState ?: JSONObject()
                            body.put(field, value)
                            limitsState = body
                            request({ it.post("/admin/settings", body); Unit }) {
                                toast(L10n.t(R.string.belka_adm_saved))
                                rowButtonHolder?.text = L10n.t(labelId) + ": " + value
                            }
                        }
                        .setNegativeButton(L10n.t(R.string.belka_str_051), null).show()
                }
                rowButtonHolder = rowButton
                limitButtons.add(rowButton to field)
                fullWidth(limitsCard, rowButton)
            }
            limitRow(R.string.belka_adm_msg, "message_limit")
            limitRow(R.string.belka_adm_hist, "history_limit")
            limitRow(R.string.belka_adm_textch, "text_channels_limit")
            limitRow(R.string.belka_adm_voicech, "voice_channels_limit")
            limitRow(R.string.belka_adm_voiceroom, "voice_room_limit")
            limitRow(R.string.belka_adm_voicemsg, "voice_message_limit")
            limitRow(R.string.belka_adm_group, "group_limit")
            val weeklyRow = horizontal()
            val weeklyBox = CheckBox(this)
            weeklyRow.addView(weeklyBox)
            weeklyRow.addView(text(L10n.t(R.string.belka_adm_weekly), 14), LinearLayout.LayoutParams(0, -2, 1f))
            limitsCard.addView(weeklyRow)
            val autoRow = horizontal()
            val autoBox = CheckBox(this)
            autoRow.addView(autoBox)
            autoRow.addView(text(L10n.t(R.string.belka_adm_autoup), 14), LinearLayout.LayoutParams(0, -2, 1f))
            limitsCard.addView(autoRow)
            val webrtcRow = horizontal()
            val webrtcBox = CheckBox(this)
            webrtcRow.addView(webrtcBox)
            webrtcRow.addView(text(L10n.t(R.string.belka_adm_webrtc), 14), LinearLayout.LayoutParams(0, -2, 1f))
            limitsCard.addView(webrtcRow)
            limitsCard.addView(text(L10n.t(R.string.belka_adm_webrtc_note), 11, BelkaStyle.muted))
            fullWidth(limitsCard, button(L10n.t(R.string.belka_adm_clean)) {
                confirmDialog(L10n.t(R.string.belka_adm_clean), L10n.t(R.string.belka_adm_clean_q)) {
                    request({ it.post("/admin/cleanup-now", JSONObject()); Unit }) {
                        toast(L10n.t(R.string.belka_adm_wiped))
                    }
                }
            })
            request({ (it.get("/admin/settings") as JSONObject) }) { loaded ->
                limitsState = loaded
                for ((rowButton, field) in limitButtons) {
                    val labelId = when (field) {
                        "message_limit" -> R.string.belka_adm_msg
                        "history_limit" -> R.string.belka_adm_hist
                        "text_channels_limit" -> R.string.belka_adm_textch
                        "voice_channels_limit" -> R.string.belka_adm_voicech
                        "voice_room_limit" -> R.string.belka_adm_voiceroom
                        "voice_message_limit" -> R.string.belka_adm_voicemsg
                        else -> R.string.belka_adm_group
                    }
                    rowButton.text = L10n.t(labelId) + ": " + loaded.optLong(field, if (field == "voice_message_limit") 10L else -1L)
                }
                weeklyBox.isChecked = loaded.optBoolean("weekly_clean", true)
                autoBox.isChecked = loaded.optBoolean("auto_update", true)
                autoBox.setOnCheckedChangeListener { _, checked ->
                    val body = limitsState ?: JSONObject()
                    body.put("auto_update", checked)
                    limitsState = body
                    request({ it.post("/admin/settings", body); Unit }) {
                        toast(L10n.t(R.string.belka_adm_saved))
                    }
                }
                webrtcBox.isChecked = loaded.optString("media_transport") == "webrtc"
                webrtcBox.setOnCheckedChangeListener { _, checked ->
                    val body = limitsState ?: JSONObject()
                    body.put("media_transport", if (checked) "webrtc" else "websocket")
                    limitsState = body
                    request({ it.post("/admin/settings", body); Unit }) {
                        toast(L10n.t(R.string.belka_adm_saved))
                    }
                }
                // Напоминание только администраторам: вышла новая версия сервера
                // или Android APK. Диалог сам закрывается через 10 секунд.
                request({ (it.get("/admin/update-check?force=1") as JSONObject) }) { upd ->
                    val updParts = mutableListOf<String>()
                    if (upd.optBoolean("server_update")) {
                        updParts.add(L10n.t(R.string.belka_fmt_upd_server, upd.optString("server_latest")))
                    }
                    if (upd.optBoolean("apk_update")) {
                        val apkName = upd.optJSONObject("apk_latest")?.optString("versionName").orEmpty()
                        updParts.add(L10n.t(R.string.belka_fmt_upd_apk, apkName))
                    }
                    if (updParts.isNotEmpty() && !isDestroyed) {
                        val dialog = AlertDialog.Builder(this)
                            .setTitle(L10n.t(R.string.belka_adm_upd_title))
                            .setMessage(updParts.joinToString("\n"))
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (dialog.isShowing) dialog.dismiss()
                        }, 10_000)
                    }
                }
                weeklyBox.setOnCheckedChangeListener { _, checked ->
                    val body = limitsState ?: JSONObject()
                    body.put("weekly_clean", checked)
                    limitsState = body
                    request({ it.post("/admin/settings", body); Unit }) {
                        toast(L10n.t(R.string.belka_adm_saved))
                    }
                }
            }
        }
        val connectionCard = settingsCard(groups, L10n.t(R.string.belka_str_032))
        connectionCard.addView(text(L10n.t(R.string.belka_fmt_027, network.label) + chosenInstanceName.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty(), 17, bold = true))
        connectionCard.addView(text(
            if (network == Network.YGG)
                L10n.t(R.string.belka_str_274)
            else
                L10n.t(R.string.belka_str_275),
            13, BelkaStyle.muted,
        ))
        fullWidth(connectionCard, button(L10n.t(R.string.belka_fmt_028, otherNetwork().label), action = ::switchNetwork))
        fullWidth(connectionCard, button(L10n.t(R.string.belka_str_pick_instance), icon = BelkaIcon.SETTINGS) {
            connectTransport(network)
        })
        connectionCard.addView(text(
            L10n.t(R.string.belka_str_276),
            11, BelkaStyle.muted,
        ))
        // Фоновая работа: на части устройств (EMUI и т.п.) система усыпляет
        // даже foreground-службу — звонок и Ygg-нода умирают в фоне.
        val powerManager = getSystemService(android.os.PowerManager::class.java)
        val ignoringBattery = runCatching { powerManager?.isIgnoringBatteryOptimizations(packageName) == true }.getOrDefault(false)
        connectionCard.addView(text(
            if (ignoringBattery)
                L10n.t(R.string.belka_str_281)
            else
                L10n.t(R.string.belka_str_282),
            11, BelkaStyle.muted,
        ))
        if (!ignoringBattery) {
            fullWidth(connectionCard, button(L10n.t(R.string.belka_str_283)) {
                runCatching {
                    startActivity(
                        Intent(
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName"),
                        )
                    )
                }.onFailure {
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
            })
        }

        val soundsCard = settingsCard(groups, L10n.t(R.string.belka_str_284))
        soundsCard.addView(soundToggleRow(L10n.t(R.string.belka_str_285), prefs.getBoolean("ringSound", true)) { checked ->
            prefs.edit().putBoolean("ringSound", checked).apply()
            if (!checked) stopRing()
        })
        soundsCard.addView(soundToggleRow(L10n.t(R.string.belka_str_286), prefs.getBoolean("notifSound", true)) { checked ->
            prefs.edit().putBoolean("notifSound", checked).apply()
            if (!checked) notifPlayer?.stop()
        })
        soundsCard.addView(soundToggleRow(L10n.t(R.string.belka_str_voice_autoplay), prefs.getBoolean("voiceAutoPlay", true)) { checked ->
            prefs.edit().putBoolean("voiceAutoPlay", checked).apply()
        })

        val updates = settingsCard(groups, L10n.t(R.string.belka_str_287))
        val updateStatus = text(updateStatusText(), 14, BelkaStyle.muted)
        updateStatusView = updateStatus
        updates.addView(updateStatus)
        val updateAction = button(L10n.t(R.string.belka_str_217)) { startUpdateFlow() }
        updateActionButton = updateAction
        fullWidth(updates, updateAction)
        fullWidth(updates, button(L10n.t(R.string.belka_str_288)) { checkForUpdate(true) })
        updates.addView(text(
            L10n.t(R.string.belka_str_289),
            11, BelkaStyle.muted,
        ))
        refreshUpdateViews()

        val support = settingsCard(groups, L10n.t(R.string.belka_str_290))
        fullWidth(support, button(L10n.t(R.string.belka_str_291), icon = BelkaIcon.CHAT, action = ::patchNotes))
        fullWidth(support, button(L10n.t(R.string.belka_str_292), action = ::donations))
        if (isAdmin) fullWidth(support, button(L10n.t(R.string.belka_str_293), action = ::reviewRequests))
        fullWidth(groups, button(L10n.t(R.string.belka_str_294)) {
            calls?.hangup()
            request({ api ->
                SavedSession(this, api.network, api.baseUrl).clear()
                try { api.post("/logout") } finally { api.clearCookies() }
            }, onError = { connectTransport(network) }) { connectTransport(network) }
        }.apply { setTextColor(BelkaStyle.danger) })
        groups.addView(text(
            L10n.t(R.string.belka_str_logout_hint),
            12, BelkaStyle.muted,
        ))
        // Полное удаление собственного аккаунта — сервер стирает сообщения,
        // голоса, реакции, друзей, серверы владельца и все живые сессии.
        fullWidth(groups, button(L10n.t(R.string.belka_str_delete_account)) {
            prompt(L10n.t(R.string.belka_str_delete_account_password)) { password ->
                confirmDialog(L10n.t(R.string.belka_str_delete_account), L10n.t(R.string.belka_str_delete_account_q)) {
                    fun sendDelete(totp: String? = null) {
                        request({ api ->
                            val body = obj("password" to password)
                            totp?.let { body.put("totp_code", it) }
                            api.delete("/me", body)
                        }, onError = { error ->
                            val message = error.message.orEmpty()
                            if (message.contains("TOTP", ignoreCase = true)) {
                                prompt(L10n.t(R.string.belka_str_delete_account_totp)) { code -> sendDelete(code) }
                            } else toast(message)
                        }) {
                            toast(L10n.t(R.string.belka_str_delete_account_done))
                            calls?.hangup()
                            val api = connection
                            if (api != null) {
                                SavedSession(this, api.network, api.baseUrl).clear()
                                try { api.post("/logout") } finally { api.clearCookies() }
                            }
                            connectTransport(network)
                        }
                    }
                    sendDelete()
                }
            }
        }.apply { setTextColor(BelkaStyle.danger) })
        val menu = navigation(L10n.t(R.string.belka_str_259))
        content.addView(menu)
        settingsScroll = scroll
        frame(content, menu, scroll)
    }

    fun NativeActivity.soundToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = horizontal().apply { setPadding(0, dp(4), 0, dp(4)) }
        val toggle = CheckBox(this).apply {
            isChecked = checked
            contentDescription = label
            setOnCheckedChangeListener { _, value -> onChange(value) }
        }
        row.addView(toggle)
        row.addView(text(label, 14), LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

