package space.djparkour.belka

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal object BelkaStyle {
    // Единый радиус: все поверхностидолжны использовать одно значение; квадратная тема
    // обнуляет его через corner() в NativeActivity.
    const val RADIUS = 12
    // Палитра меняется в настройках: храним индекс темы и подставляем цвета.
    var background = 0xff110e0d.toInt()
    var surface = 0xff1a1513.toInt()
    var raised = 0xff241d1a.toInt()
    var outline = 0xff392f2a.toInt()
    var ink = 0xfff6efeb.toInt()
    var muted = 0xffc2b1a7.toInt()

    private data class Theme(
        val background: Int, val surface: Int, val raised: Int,
        val outline: Int, val ink: Int, val muted: Int,
    )

    private val themes = listOf(
        Theme(0xff110e0d.toInt(), 0xff1a1513.toInt(), 0xff241d1a.toInt(), 0xff392f2a.toInt(), 0xfff6efeb.toInt(), 0xffc2b1a7.toInt()),
        Theme(0xff101214.toInt(), 0xff191c1f.toInt(), 0xff22262a.toInt(), 0xff363c42.toInt(), 0xfff0f2f4.toInt(), 0xffb6bcc4.toInt()),
        Theme(0xff0c1220.toInt(), 0xff131c2e.toInt(), 0xff1b2740.toInt(), 0xff2b3d5e.toInt(), 0xffeef3ff.toInt(), 0xffb2c0dc.toInt()),
        Theme(0xff171f1b.toInt(), 0xff1e2923.toInt(), 0xff27352d.toInt(), 0xff3a4a40.toInt(), 0xfff0f7f1.toInt(), 0xffb2c6b6.toInt()),
        Theme(0xff160e17.toInt(), 0xff201722.toInt(), 0xff2b1f2e.toInt(), 0xff432f47.toInt(), 0xfff8f0fa.toInt(), 0xffcbb6d0.toInt()),
    )

    fun applyTheme(index: Int) {
        val theme = themes.getOrNull(index) ?: themes[0]
        background = theme.background
        surface = theme.surface
        raised = theme.raised
        outline = theme.outline
        ink = theme.ink
        muted = theme.muted
    }
    val danger = 0xffffa6b0.toInt()
    val dangerSurface = 0xff48232e.toInt()
    val online = 0xffa4d5a5.toInt()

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

internal enum class BelkaIcon(vararg strokes: IntArray) {
    CHAT(intArrayOf(4, 5, 20, 5, 20, 16, 11, 16, 6, 20, 6, 16, 4, 16, 4, 5), intArrayOf(8, 10, 16, 10)),
    FRIENDS,
    SERVERS,
    SETTINGS(intArrayOf(12, 3, 15, 5, 18, 5, 19, 8, 21, 12, 19, 15, 18, 19, 15, 19, 12, 21,
        9, 19, 6, 19, 5, 15, 3, 12, 5, 8, 6, 5, 9, 5, 12, 3)),
    BACK(intArrayOf(15, 6, 9, 12, 15, 18)),
    NEXT(intArrayOf(9, 6, 15, 12, 9, 18)),
    ADD(intArrayOf(12, 5, 12, 19), intArrayOf(5, 12, 19, 12)),
    PHONE(intArrayOf(5, 4, 9, 4, 10, 8, 8, 10, 10, 14, 14, 16, 16, 14, 20, 15, 20, 19, 17, 20, 12, 18, 7, 14, 4, 8, 5, 4)),
    HANG_UP(intArrayOf(3, 11, 7, 8, 12, 7, 17, 8, 21, 11, 21, 16, 16, 16, 16, 12, 8, 12, 8, 16, 3, 16, 3, 11)),
    SEND(intArrayOf(3, 4, 21, 12, 3, 20, 6, 12, 3, 4), intArrayOf(6, 12, 13, 12)),
    MIC(intArrayOf(12, 18, 12, 21)),
    SOUND(intArrayOf(3, 9, 7, 9, 12, 5, 12, 19, 7, 15, 3, 15, 3, 9)),
    HEADPHONES(intArrayOf(3, 15, 3, 11, 5, 6, 9, 3, 15, 3, 19, 6, 21, 11, 21, 15),
        intArrayOf(3, 15, 7, 15, 7, 20, 3, 20, 3, 15),
        intArrayOf(17, 15, 21, 15, 21, 20, 17, 20, 17, 15)),
    LOCK(intArrayOf(8, 8, 8, 10), intArrayOf(16, 8, 16, 10),
        intArrayOf(15, 18, 15, 21, 18, 21)),
    VIDEO,
    PAPERCLIP(intArrayOf(21, 12, 17, 16, 13, 20, 10, 21, 7, 19, 7, 16, 9, 13, 12, 10, 16, 6, 18, 4, 20, 5, 20, 7, 18, 10, 12, 16, 10, 17, 9, 17, 8, 15, 10, 13, 14, 9)),
    SCREEN(intArrayOf(12, 16, 12, 20), intArrayOf(8, 20, 16, 20)),
    HASH(intArrayOf(10, 4, 7, 20), intArrayOf(17, 4, 14, 20), intArrayOf(4, 9, 20, 9), intArrayOf(3, 15, 19, 15)),
    PLAY(intArrayOf(8, 5, 8, 19, 19, 12, 8, 5)),
    PAUSE(intArrayOf(9, 5, 9, 19), intArrayOf(15, 5, 15, 19)),
    CHECK(intArrayOf(5, 12, 10, 17, 19, 7));

    private val lines = Path().apply {
        for (points in strokes) {
            moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
        }
    }

    fun drawable(color: Int, size: Int, crossed: Boolean = false): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.65f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
            canvas.drawPath(lines, paint)
            when (this@BelkaIcon) {
                FRIENDS -> {
                    canvas.drawCircle(10f, 8f, 3f, paint)
                    canvas.drawArc(3f, 13f, 17f, 24f, 180f, 180f, false, paint)
                    canvas.drawArc(13f, 5f, 19f, 11f, -70f, 145f, false, paint)
                    canvas.drawArc(14f, 13f, 22f, 24f, -85f, 85f, false, paint)
                }
                SERVERS -> {
                    canvas.drawRoundRect(4f, 4f, 20f, 10f, 2f, 2f, paint)
                    canvas.drawRoundRect(4f, 14f, 20f, 20f, 2f, 2f, paint)
                    canvas.drawCircle(7.5f, 7f, .4f, paint)
                    canvas.drawCircle(7.5f, 17f, .4f, paint)
                }
                SETTINGS -> canvas.drawCircle(12f, 12f, 3f, paint)
                MIC -> {
                    canvas.drawRoundRect(9f, 3f, 15f, 14f, 3f, 3f, paint)
                    canvas.drawArc(6f, 6f, 18f, 18f, 0f, 180f, false, paint)
                }
                SOUND -> {
                    canvas.drawArc(9f, 7f, 17f, 17f, -50f, 100f, false, paint)
                    canvas.drawArc(7f, 4f, 21f, 20f, -50f, 100f, false, paint)
                }
                LOCK -> {
                    canvas.drawRoundRect(6f, 10f, 18f, 20f, 2f, 2f, paint)
                    canvas.drawArc(8f, 4f, 16f, 13f, 180f, 180f, false, paint)
                }
                VIDEO -> {
                    canvas.drawRoundRect(3f, 6f, 20f, 18f, 2f, 2f, paint)
                    canvas.drawCircle(12f, 12f, 3.2f, paint)
                }
                SCREEN -> canvas.drawRoundRect(3f, 4f, 21f, 16f, 2f, 2f, paint)
                else -> Unit
            }
            if (crossed) canvas.drawLine(4f, 4f, 20f, 20f, paint)
            canvas.restoreToCount(saved)
        }

        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Drawables report transparency through their alpha channel")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }.apply { setBounds(0, 0, size, size) }
}
