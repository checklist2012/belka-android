package space.djparkour.belka

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal object BelkaStyle {
    // Единый радиус: все поверхности должны использовать одно значение; квадратная тема
    // обнуляет его через corner() в NativeActivity.
    const val RADIUS = 12
    // Палитра меняется в настройках: храним индекс темы и подставляем цвета.
    var background = 0xff110e0d.toInt()
    var surface = 0xff1a1513.toInt()
    var raised = 0xff241d1a.toInt()
    var outline = 0xff392f2a.toInt()
    var ink = 0xfff6efeb.toInt()
    var muted = 0xffc2b1a7.toInt()
    // Акцент не выбирается отдельно: он запечён в каждую тему и сочетается с фоном.
    var accent = 0xffc3c2c2.toInt()

    internal data class Theme(
        val background: Int, val surface: Int, val raised: Int,
        val outline: Int, val ink: Int, val muted: Int, val accent: Int,
    )

    /** 12 фоновых палитр — по 4 в трёх рядах, как и на сайте. */
    internal val themes = listOf(
        Theme(0xff110e0d.toInt(), 0xff1a1513.toInt(), 0xff241d1a.toInt(), 0xff392f2a.toInt(), 0xfff6efeb.toInt(), 0xffc2b1a7.toInt(), 0xffc3c2c2.toInt()),
        Theme(0xff0d1a13.toInt(), 0xff14261c.toInt(), 0xff1d3528.toInt(), 0xff2f5340.toInt(), 0xffd8f0e0.toInt(), 0xff93b9a3.toInt(), 0xff7fc99f.toInt()),
        Theme(0xff0b1420.toInt(), 0xff121e2e.toInt(), 0xff1a2b40.toInt(), 0xff2b4562.toInt(), 0xffeaf4ff.toInt(), 0xffa8c1d8.toInt(), 0xffa8d8ff.toInt()),
    )

    internal fun themeAt(index: Int): Theme = themes.getOrNull(index) ?: themes[0]

    fun applyTheme(index: Int) {
        val theme = themeAt(index)
        background = theme.background
        surface = theme.surface
        raised = theme.raised
        outline = theme.outline
        ink = theme.ink
        muted = theme.muted
        accent = theme.accent
    }
    val danger = 0xffffa6b0.toInt()
    val dangerSurface = 0xff48232e.toInt()
    val online = 0xffa4d5a5.toInt()

    /** Собственная галочка вместо системной: та же геометрия, что у кнопок. */
    fun checkDrawable(checked: Boolean, color: Int, size: Int): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            this.color = color
        }
        override fun draw(canvas: Canvas) {
            val b = bounds
            canvas.drawRoundRect(b.left + 1f, b.top + 1f, b.right - 1f, b.bottom - 1f, 4f, 4f, paint)
            if (checked) {
                val mark = Path().apply {
                    moveTo(b.left + size * .24f, b.top + size * .52f)
                    lineTo(b.left + size * .44f, b.top + size * .72f)
                    lineTo(b.left + size * .78f, b.top + size * .30f)
                }
                canvas.drawPath(mark, paint)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        override fun getIntrinsicWidth(): Int = size
        override fun getIntrinsicHeight(): Int = size
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }.apply { setBounds(0, 0, size, size) }

    fun brighter(color: Int, amount: Float = .14f): Int = mix(color, Color.WHITE, amount)

    fun mix(base: Int, tint: Int, amount: Float): Int {
        fun blend(from: Int, to: Int) = (from + (to - from) * amount).toInt()
        return Color.rgb(
            blend(Color.red(base), Color.red(tint)),
            blend(Color.green(base), Color.green(tint)),
            blend(Color.blue(base), Color.blue(tint)),
        )
    }
}

/** Минимальный парсер абсолютных SVG-команд (M/L/H/V/C/A/Z) из unit-таблицы иконок. */
internal fun svgPath(data: String): Path {
    val tokens = Regex("[MLHVCZA]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)").findAll(data).map { it.value }.toList()
    val path = Path()
    var i = 0
    var x = 0f; var y = 0f; var sx = 0f; var sy = 0f
    fun num(): Float = tokens.getOrNull(i++)?.toFloatOrNull() ?: 0f
    while (i < tokens.size) {
        when (tokens[i++]) {
            "M" -> { x = num(); y = num(); path.moveTo(x, y); sx = x; sy = y }
            "L" -> { x = num(); y = num(); path.lineTo(x, y) }
            "H" -> { x = num(); path.lineTo(x, y) }
            "V" -> { y = num(); path.lineTo(x, y) }
            "C" -> { val c1x = num(); val c1y = num(); val c2x = num(); val c2y = num(); x = num(); y = num()
                path.cubicTo(c1x, c1y, c2x, c2y, x, y) }
            "A" -> { num(); num(); num(); num(); num(); x = num(); y = num(); path.lineTo(x, y) }
            "Z" -> { path.close(); x = sx; y = sy }
        }
    }
    return path
}

/** Единая символьная библиотека: те же pathData, что и у SVG-символов на сайте. */
internal object BelkaIcons {
    const val CHAT = "M12 4C7.6 4 4 7.5 4 11.7C4 14 5.1 16.1 6.8 17.5L6 20.5L10 19C10.6 19.1 11.3 19.2 12 19.2C16.4 19.2 20 15.7 20 11.7C20 7.5 16.4 4 12 4Z"
    const val FRIENDS = "M9 5C7.34 5 6 6.34 6 8C6 9.66 7.34 11 9 11C10.66 11 12 9.66 12 8C12 6.34 10.66 5 9 5Z M16 6C14.62 6 13.5 7.12 13.5 8.5C13.5 9.88 14.62 11 16 11C17.38 11 18.5 9.88 18.5 8.5C18.5 7.12 17.38 6 16 6Z M4 20V18.5A5 5 0 0 1 14 18.5V20 M16 13.5A5 5 0 0 1 21 18.5V20"
    const val ADD_FRIEND = "M9 4.5C7.34 4.5 6 5.84 6 7.5C6 9.16 7.34 10.5 9 10.5C10.66 10.5 12 9.16 12 7.5C12 5.84 10.66 4.5 9 4.5Z M3 20V18.5A6 6 0 0 1 15 18.5V20 M19 6V14 M15 10H23"
    const val SERVERS = "M4 5H20A1 1 0 0 1 21 6V9A1 1 0 0 1 20 10H4A1 1 0 0 1 3 9V6A1 1 0 0 1 4 5Z M4 14H20A1 1 0 0 1 21 15V18A1 1 0 0 1 20 19H4A1 1 0 0 1 3 18V15A1 1 0 0 1 4 14Z M7 7.5H7.01 M7 16.5H7.01"
    const val SETTINGS = "M12 7C14.76 7 17 9.24 17 12C17 14.76 14.76 17 12 17C9.24 17 7 14.76 7 12C7 9.24 9.24 7 12 7Z M12 2V5 M12 19V22 M2 12H5 M19 12H22 M4.9 4.9L7 7 M17 17L19.1 19.1 M19.1 4.9L17 7 M7 17L4.9 19.1 M12 9.5C13.5 9.5 14.5 10.5 14.5 12C14.5 13.5 13.5 14.5 12 14.5C10.5 14.5 9.5 13.5 9.5 12C9.5 10.5 10.5 9.5 12 9.5Z"
    const val BACK = "M15 5L8 12L15 19"
    const val NEXT = "M9 5L16 12L9 19"
    const val ADD = "M12 5V19M5 12H19"
    const val PHONE = "M5.5 3.5H9L10.2 8.2L8.4 10.1C9.4 12.6 11.4 14.6 13.9 15.6L15.8 13.8L20.5 15V18.5C20.5 19.6 19.6 20.5 18.5 20.5C10.5 20.5 3.5 13.5 3.5 5.5C3.5 4.4 4.4 3.5 5.5 3.5Z"
    const val HANG_UP = "M3.5 11.5C7 8.5 17 8.5 20.5 11.5V16.5H15.5V13.5C13.7 12.8 10.3 12.8 8.5 13.5V16.5H3.5V11.5Z"
    const val SEND = "M21 3L3 10.5L9.5 13.5L12.5 21L21 3Z M9.5 13.5L21 3"
    const val MIC = "M12 3C10.3 3 9 4.3 9 6V12C9 13.7 10.3 15 12 15C13.7 15 15 13.7 15 12V6C15 4.3 13.7 3 12 3Z M5 11V12C5 15.9 8.1 19 12 19C15.9 19 19 15.9 19 12V11 M12 19V21 M8 21H16"
    const val SOUND = "M4 9H8L13 4V20L8 15H4V9Z M16.5 8.5C18 10 18 14 16.5 15.5 M19 6C21.7 8.7 21.7 15.3 19 18"
    const val BELL = "M18 8A6 6 0 0 0 6 8C6 13 4 15 4 15H20C20 15 18 13 18 8Z M10 18A2 2 0 0 0 14 18"
    const val HEADPHONES = "M3 14V11C3 6 6.4 3 12 3C17.6 3 21 6 21 11V14 M3 14H6V19C6 19.6 5.6 20 5 20C4.4 20 4 19.6 4 19V14 M21 14H18V19C18 19.6 18.4 20 19 20C19.6 20 20 19.6 20 19V14"
    const val LOCK = "M6.5 10H17.5A1.5 1.5 0 0 1 19 11.5V18.5A1.5 1.5 0 0 1 17.5 20H6.5A1.5 1.5 0 0 1 5 18.5V11.5A1.5 1.5 0 0 1 6.5 10Z M8 10V7A4 4 0 0 1 16 7V10 M12 15.5V16.5"
    const val VIDEO = "M3 7H16V17H3V7Z M16 10L21 6.5V17.5L16 14V10Z"
    const val PAPERCLIP = "M21.44 11.05L12.25 20.24A6 6 0 0 1 3.76 11.75L12.95 2.56A4 4 0 0 1 18.61 8.22L9.41 17.41A2 2 0 0 1 6.58 14.58L15.07 6.1"
    const val SCREEN = "M4 4H20V16H4V4Z M9 20H15 M12 16V20 M9 10L12 7L15 10 M12 7V13"
    const val HASH = "M9 3L7 21 M15 3L13 21 M4 9H20 M3 15H19"
    const val PLAY = "M8 5L19 12L8 19Z"
    const val PAUSE = "M9 5V19 M15 5V19"
    const val CHECK = "M5 12L10 17L19 7"
    const val HEART = "M12 20C12 20 4 15.5 4 10.2C4 7.7 6 6 8.2 6C9.6 6 10.9 6.7 12 8.2C13.1 6.7 14.4 6 15.8 6C18 6 20 7.7 20 10.2C20 15.5 12 20 12 20Z"
    const val GRID = "M4 4H10V10H4V4Z M14 4H20V10H14V4Z M4 14H10V20H4V14Z M14 14H20V20H14V14Z"
    const val EXTERNAL = "M14 4H20V10 M20 4L11 13 M18 14V19A1 1 0 0 1 17 20H5A1 1 0 0 1 4 19V7A1 1 0 0 1 5 6H10"
    const val SLASH = "M4 4L20 20"
    private val pathCache = mutableMapOf<BelkaIcon, Path>()

    fun path(icon: BelkaIcon): Path = pathCache.getOrPut(icon) { svgPath(
        when (icon) {
            BelkaIcon.CHAT -> CHAT
            BelkaIcon.FRIENDS -> FRIENDS
            BelkaIcon.ADD_FRIEND -> ADD_FRIEND
            BelkaIcon.SERVERS -> SERVERS
            BelkaIcon.SETTINGS -> SETTINGS
            BelkaIcon.BACK -> BACK
            BelkaIcon.NEXT -> NEXT
            BelkaIcon.ADD -> ADD
            BelkaIcon.PHONE -> PHONE
            BelkaIcon.HANG_UP -> HANG_UP
            BelkaIcon.SEND -> SEND
            BelkaIcon.MIC -> MIC
            BelkaIcon.SOUND -> SOUND
            BelkaIcon.BELL -> BELL
            BelkaIcon.HEADPHONES -> HEADPHONES
            BelkaIcon.LOCK -> LOCK
            BelkaIcon.VIDEO -> VIDEO
            BelkaIcon.PAPERCLIP -> PAPERCLIP
            BelkaIcon.SCREEN -> SCREEN
            BelkaIcon.HASH -> HASH
            BelkaIcon.PLAY -> PLAY
            BelkaIcon.PAUSE -> PAUSE
            BelkaIcon.CHECK -> CHECK
            BelkaIcon.HEART -> HEART
            BelkaIcon.GRID -> GRID
            BelkaIcon.EXTERNAL -> EXTERNAL
            else -> ADD
        }
    ) }
}

internal enum class BelkaIcon {
    CHAT, FRIENDS, ADD_FRIEND, SERVERS, SETTINGS, BACK, NEXT, ADD, PHONE, HANG_UP, SEND,
    MIC, SOUND, BELL, HEADPHONES, LOCK, VIDEO, PAPERCLIP, SCREEN, HASH, PLAY, PAUSE, CHECK, HEART, GRID, EXTERNAL,
    ;

    fun drawable(color: Int, size: Int, crossed: Boolean = false): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
            canvas.drawPath(BelkaIcons.path(this@BelkaIcon), paint)
            if (crossed) canvas.drawPath(svgPath(BelkaIcons.SLASH), paint)
            canvas.restoreToCount(saved)
        }
        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }.apply { setBounds(0, 0, size, size) }
}
