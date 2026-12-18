package space.djparkour.belka

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * Локализация Belka: строки лежат в strings.xml (values = английский по
 * умолчанию, values-ru/-zh/-hi — переводы). Выбор языка: системная локаль
 * (если в настройках пусто) или явный выбор пользователя в настройках —
 * применяется через attachBaseContext с обёрткой контекста локалью.
 */
object L10n {
    @Volatile
    var app: Context? = null

    // Реальная системная локаль запоминается один раз, до любых переопределений.
    // Без неё вариант «системный язык» не может вернуть UI обратно: раньше
    // Locale.setDefault() оставался от предыдущего языка навсегда.
    private val systemLocale: Locale by lazy {
        Resources.getSystem().configuration.getLocales().get(0) ?: Locale.getDefault()
    }

    fun t(id: Int, vararg args: Any?): String {
        val ctx = app ?: return ""
        return try {
            ctx.resources.getString(id, *args)
        } catch (error: Exception) {
            ""
        }
    }

    fun savedLang(context: Context): String =
        context.getSharedPreferences("belka-ui", Context.MODE_PRIVATE).getString("lang", "").orEmpty()

    fun saveLang(context: Context, lang: String) {
        context.getSharedPreferences("belka-ui", Context.MODE_PRIVATE).edit().putString("lang", lang).apply()
    }

    /** Код локали -> отображаемое имя на родном языке для выбора в настройках. */
    fun displayName(code: String): String = when (code) {
        "en" -> "English"
        "ru" -> "Русский"
        "zh" -> "中文"
        "hi" -> "हिन्दी"
        else -> "System"
    }

    /**
     * Всегда строим свежий ConfigurationContext из неизменённых ресурсов.
     * Пустой код означает «системный язык» и теперь тоже даёт корректную
     * локаль (а не оставляет предыдущую через глобальный Locale.getDefault).
     */
    fun wrap(context: Context): Context {
        val code = savedLang(context)
        val locale = if (code.isEmpty()) systemLocale
            else runCatching { Locale.forLanguageTag(code) }.getOrDefault(systemLocale)
        val conf = Configuration(context.resources.configuration)
        conf.setLocale(locale)
        conf.setLayoutDirection(locale)
        return context.createConfigurationContext(conf)
    }
}
