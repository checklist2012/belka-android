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
    var accent = 0xffd9a679.toInt()

    internal data class Theme(
        val background: Int, val surface: Int, val raised: Int,
        val outline: Int, val ink: Int, val muted: Int, val accent: Int,
    )

    /** 12 фоновых палитр — по 4 в трёх рядах, как и на сайте. */
    internal val themes = listOf(
        Theme(0x161413.toInt(), 0x1e1b19.toInt(), 0x26221f.toInt(), 0x3b3531.toInt(), 0xf5f3f0.toInt(), 0xc9c3bb.toInt(), 0xe8ded2.toInt()),
        Theme(0x141517.toInt(), 0x1c1d1f.toInt(), 0x242629.toInt(), 0x383b3f.toInt(), 0xf2f3f4.toInt(), 0xc3c6c9.toInt(), 0xe6e8ea.toInt()),
        Theme(0x13161b.toInt(), 0x1b1f26.toInt(), 0x242a33.toInt(), 0x37434f.toInt(), 0xeef2f5.toInt(), 0xbcc8d1.toInt(), 0xdfe8ef.toInt()),
        Theme(0x141715.toInt(), 0x1c201d.toInt(), 0x252a26.toInt(), 0x38423b.toInt(), 0xeef2ee.toInt(), 0xc0c9c1.toInt(), 0xe2eae1.toInt()),
        Theme(0x17151a.toInt(), 0x1f1c23.toInt(), 0x28242e.toInt(), 0x403848.toInt(), 0xf3eef5.toInt(), 0xc8bfd0.toInt(), 0xe8e0ee.toInt()),
        Theme(0x101010.toInt(), 0x181818.toInt(), 0x202020.toInt(), 0x343434.toInt(), 0xf5f5f5.toInt(), 0xc5c5c5.toInt(), 0xededed.toInt()),
        Theme(0x15141a.toInt(), 0x1d1c23.toInt(), 0x26242e.toInt(), 0x3b3748.toInt(), 0xf1eef7.toInt(), 0xc3bdcf.toInt(), 0xe5e0ee.toInt()),
        Theme(0x131718.toInt(), 0x1b2021.toInt(), 0x242a2b.toInt(), 0x374244.toInt(), 0xedf2f2.toInt(), 0xbdc8c9.toInt(), 0xdfe9e9.toInt()),
        Theme(0x171511.toInt(), 0x1f1c17.toInt(), 0x28241e.toInt(), 0x423a30.toInt(), 0xf5f0e8.toInt(), 0xcfc5b6.toInt(), 0xece2d2.toInt()),
        Theme(0x171416.toInt(), 0x1f1b1e.toInt(), 0x282329.toInt(), 0x423640.toInt(), 0xf5eef1.toInt(), 0xcfc0c7.toInt(), 0xecdfe4.toInt()),
        Theme(0x131619.toInt(), 0x1b1f23.toInt(), 0x242a2f.toInt(), 0x37424a.toInt(), 0xeef2f5.toInt(), 0xbdc7cf.toInt(), 0xdfe8ee.toInt()),
        Theme(0x151417.toInt(), 0x1d1c20.toInt(), 0x26242a.toInt(), 0x3b3740.toInt(), 0xf2eff4.toInt(), 0xc6c1cb.toInt(), 0xe6e1ea.toInt()),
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

internal enum class BelkaIcon(vararg strokes: IntArray) {
    CHAT(intArrayOf(4, 5, 20, 5, 20, 16, 15, 16, 12, 20, 9, 16, 4, 16, 4, 5), intArrayOf(8, 10, 16, 10)),
    FRIENDS,
    SERVERS,
    SETTINGS(intArrayOf(12, 3, 15, 5, 18, 5, 19, 8, 21, 12, 19, 15, 18, 19, 15, 19, 12, 21,
        9, 19, 6, 19, 5, 15, 3, 12, 5, 8, 6, 5, 9, 5, 12, 3)),
    BACK(intArrayOf(15, 6, 9, 12, 15, 18)),
    NEXT(intArrayOf(9, 6, 15, 12, 9, 18)),
    ADD(intArrayOf(12, 5, 12, 19), intArrayOf(5, 12, 19, 12)),
    PHONE(intArrayOf(5, 5, 9, 5, 10, 9, 8, 11, 11, 14, 14, 12, 19, 15, 19, 19, 16, 20, 11, 18, 6, 14, 4, 9, 5, 5)),
    HANG_UP(intArrayOf(3, 11, 7, 8, 12, 7, 17, 8, 21, 11, 21, 16, 16, 16, 16, 12, 8, 12, 8, 16, 3, 16, 3, 11)),
    SEND(intArrayOf(3, 4, 21, 12, 3, 20, 6, 12, 3, 4), intArrayOf(6, 12, 13, 12)),
    MIC(intArrayOf(12, 18, 12, 21)),
    SOUND(intArrayOf(3, 9, 7, 9, 12, 5, 12, 19, 7, 15, 3, 15, 3, 9)),
    HEADPHONES(intArrayOf(3, 15, 3, 11, 5, 6, 9, 3, 15, 3, 19, 6, 21, 11, 21, 15),
        intArrayOf(3, 15, 7, 15, 7, 20, 3, 20, 3, 15),
        intArrayOf(17, 15, 21, 15, 21, 20, 17, 20, 17, 15)),
    LOCK(intArrayOf(8, 8, 8, 10), intArrayOf(16, 8, 16, 10),
        intArrayOf(12, 14, 12, 16)),
    VIDEO,
    PAPERCLIP(intArrayOf(16, 5, 8, 13, 7, 15, 8, 18, 11, 19, 15, 17, 18, 14, 19, 11, 18, 8, 15, 7, 12, 8, 11, 10, 11, 13, 14, 10)),
    SCREEN(intArrayOf(12, 16, 12, 20), intArrayOf(8, 20, 16, 20)),
    HASH(intArrayOf(10, 4, 8, 20), intArrayOf(14, 4, 16, 20), intArrayOf(3, 9, 21, 9), intArrayOf(3, 15, 21, 15)),
    PLAY(intArrayOf(8, 5, 8, 19, 18, 12, 8, 5)),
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
            strokeWidth = 1.8f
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
                    canvas.drawCircle(9f, 8f, 3f, paint)
                    canvas.drawArc(2.5f, 14f, 15.5f, 21f, 180f, 180f, false, paint)
                    canvas.drawCircle(16f, 9f, 2.5f, paint)
                    canvas.drawArc(12f, 13f, 21.5f, 20f, 180f, 180f, false, paint)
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
                    canvas.drawCircle(12f, 14f, .6f, paint)
                }
                VIDEO -> {
                    canvas.drawRoundRect(3f, 6f, 21f, 18f, 2f, 2f, paint)
                    canvas.drawCircle(12f, 12f, 3f, paint)
                }
                SCREEN -> canvas.drawRoundRect(3f, 6f, 21f, 18f, 2f, 2f, paint)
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
