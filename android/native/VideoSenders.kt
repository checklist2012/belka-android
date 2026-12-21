package space.djparkour.belka

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs

/** Веб-приёмник рисует только кадры не шире 960 и не выше 540. */
private fun fitJpeg(bytes: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth in 1..960 && bounds.outHeight in 1..540 && bytes.size <= 55 * 1024) return bytes
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val scale = minOf(960f / bitmap.width, 540f / bitmap.height, 1f)
    val scaled = if (scale < 1f) {
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    } else bitmap
    val out = scaled.toJpeg()
    if (scaled !== bitmap) scaled.recycle()
    bitmap.recycle()
    return out
}

private fun Bitmap.toJpeg(maxBytes: Int = 52 * 1024): ByteArray? {
    val out = ByteArrayOutputStream()
    if (!compress(Bitmap.CompressFormat.JPEG, 55, out)) return null
    var bytes = out.toByteArray()
    if (bytes.size <= maxBytes) return bytes
    val scaled = Bitmap.createScaledBitmap(this, maxOf(1, width / 2), maxOf(1, height / 2), true)
    val retry = ByteArrayOutputStream()
    if (scaled.compress(Bitmap.CompressFormat.JPEG, 45, retry)) bytes = retry.toByteArray()
    if (scaled !== this) scaled.recycle()
    return bytes.takeIf { it.size <= maxBytes }
}

private fun Image.toNv21(): ByteArray {
    val width = this.width
    val height = this.height
    val out = ByteArray(width * height * 3 / 2)
    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]
    val yBuffer = yPlane.buffer.duplicate()
    val uBuffer = uPlane.buffer.duplicate()
    val vBuffer = vPlane.buffer.duplicate()
    val rowTemp = ByteArray(maxOf(yPlane.rowStride, uPlane.rowStride, vPlane.rowStride))
    var pos = 0
    for (row in 0 until height) {
        yBuffer.position(row * yPlane.rowStride)
        val count = minOf(width, yBuffer.remaining())
        yBuffer.get(rowTemp, 0, count)
        System.arraycopy(rowTemp, 0, out, pos, count)
        pos += width
    }
    for (row in 0 until height / 2) {
        for (col in 0 until width / 2) {
            out[pos++] = vBuffer.get(row * vPlane.rowStride + col * vPlane.pixelStride)
            out[pos++] = uBuffer.get(row * uPlane.rowStride + col * uPlane.pixelStride)
        }
    }
    return out
}

private fun transformNv21(
    source: ByteArray, width: Int, height: Int, rotation: Int, mirror: Boolean,
    outWidth: Int, outHeight: Int,
): ByteArray {
    if (rotation == 0 && !mirror && width == outWidth && height == outHeight) return source
    val output = ByteArray(outWidth * outHeight * 3 / 2)
    val swapped = rotation == 90 || rotation == 270
    val rotatedWidth = if (swapped) height else width
    val rotatedHeight = if (swapped) width else height
    for (y in 0 until outHeight) {
        val ry = y * rotatedHeight / outHeight
        for (x in 0 until outWidth) {
            val rotatedX = x * rotatedWidth / outWidth
            val rx = if (mirror) rotatedWidth - 1 - rotatedX else rotatedX
            val sx: Int
            val sy: Int
            when (rotation) {
                90 -> { sx = ry; sy = height - 1 - rx }
                180 -> { sx = width - 1 - rx; sy = height - 1 - ry }
                270 -> { sx = width - 1 - ry; sy = rx }
                else -> { sx = rx; sy = ry }
            }
            output[y * outWidth + x] = source[sy * width + sx]
            if (x % 2 == 0 && y % 2 == 0) {
                val from = width * height + sy / 2 * width + sx / 2 * 2
                val to = outWidth * outHeight + y / 2 * outWidth + x
                output[to] = source[from]
                output[to + 1] = source[from + 1]
            }
        }
    }
    return output
}

/**
 * Камера: повторное превью в YUV и JPEG‑кадры низкого разрешения.
 * Still-capture по кругу на части устройств не даёт кадров без превью
 * (чёрный экран у собеседника), поэтому идём стандартным путём.
 */
internal class CameraCapturer(
    context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onStopped: () -> Unit,
) : Closeable {
    /** Текущая камера: false — основная, true — фронтальная. */
    @Volatile var front = false
        private set
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("belka-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private val lock = Any()
    @Volatile private var running = false
    private var lastSent = 0L
    private var camLastSig: IntArray? = null
    private var camLastSigSentAt = 0L
    private var rotateDegrees = 0

    /** Сигнатура кадра камеры по Y-плоскости (16×9 точек): статичная сцена не шлётся кадрами впустую. */
    private fun camImageSignature(image: Image): IntArray {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()
        val out = IntArray(144)
        for (gy in 0 until 9) {
            val row = ((gy + 0.5) * image.height / 9).toInt().coerceIn(0, image.height - 1)
            for (gx in 0 until 16) {
                val col = ((gx + 0.5) * image.width / 16).toInt().coerceIn(0, image.width - 1)
                out[gy * 16 + gx] = buffer.get(row * plane.rowStride + col).toInt() and 0xFF
            }
        }
        return out
    }

    private fun camSigUnchanged(sig: IntArray): Boolean {
        val prev = camLastSig ?: return false
        var diff = 0L
        for (i in sig.indices) diff += kotlin.math.abs(sig[i] - prev[i])
        return diff / sig.size <= 4
    }

    fun start(frontCamera: Boolean = false) {
        if (running) return
        running = true
        front = frontCamera
        val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val id = manager.cameraIdList.firstOrNull { cameraId ->
            manager.getCameraCharacteristics(cameraId).get(CameraCharacteristics.LENS_FACING) == wanted
        } ?: manager.cameraIdList.firstOrNull { cameraId ->
            manager.getCameraCharacteristics(cameraId).get(CameraCharacteristics.LENS_FACING) != wanted
        } ?: manager.cameraIdList.firstOrNull()
        if (id == null) { stop(); return }
        val chars = manager.getCameraCharacteristics(id)
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        // Поворот кадра в вертикаль — по часовой на sensorOrientation для обеих
        // камер (270° для фронтальной давало перевёрнутую картинку после флипа);
        // зеркальность фронталки убираемscale-ом ниже в обработчике кадров.
        rotateDegrees = sensorOrientation % 360
        val sizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        if (sizes.isEmpty()) { stop(); return }
        val size = sizes.minByOrNull { abs(it.width - 640) + abs(it.height - 360) } ?: sizes[0]
        val imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ source ->
            // acquireLatestImage на закрытом ридере бросает IllegalStateException —
            // без catch это необработанное исключение на handler-потоке = краш приложения.
            val image = try {
                source.acquireLatestImage()
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                if (source !== reader) return@setOnImageAvailableListener
                val now = android.os.SystemClock.elapsedRealtime()
                if (!running || now - lastSent < 80) return@setOnImageAvailableListener
                lastSent = now
                // Неподвижная сцена: пропускаем кодирование и отправку,
                // keepalive раз в секунду держит плейт у приёмника.
                val camSig = camImageSignature(image)
                val camUnchanged = camSigUnchanged(camSig)
                camLastSig = camSig
                if (camUnchanged && now - camLastSigSentAt < 1000) return@setOnImageAvailableListener
                camLastSigSentAt = now
                val swapped = rotateDegrees == 90 || rotateDegrees == 270
                val width = if (swapped) image.height else image.width
                val height = if (swapped) image.width else image.height
                val scale = minOf(960f / width, 540f / height, 1f)
                val outWidth = ((width * scale).toInt() and -2).coerceAtLeast(2)
                val outHeight = ((height * scale).toInt() and -2).coerceAtLeast(2)
                val pixels = transformNv21(
                    image.toNv21(), image.width, image.height, rotateDegrees, front, outWidth, outHeight,
                )
                val yuv = YuvImage(pixels, ImageFormat.NV21, outWidth, outHeight, null)
                val buffer = ByteArrayOutputStream()
                if (!yuv.compressToJpeg(Rect(0, 0, outWidth, outHeight), 65, buffer)) return@setOnImageAvailableListener
                val bytes = buffer.toByteArray()
                if (bytes.size <= 52 * 1024) onFrame(bytes) else fitJpeg(bytes)?.let(onFrame)
            } catch (_: RuntimeException) {
                // Один битый кадр не должен ронять захват.
            } catch (_: OutOfMemoryError) {
                // Декод/масштаб кадра съел память — пропускаем кадр, не падаем.
            } finally {
                image.close()
            }
        }, handler)
        runCatching {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    // stop() мог уже пройти на UI-потоке, пока камера открывалась:
                    // не принимаем устройство/сессию в мёртвый захват.
                    val accepted = synchronized(lock) {
                        if (running) { device = camera; true } else false
                    }
                    if (!accepted) { runCatching { camera.close() }; return }
                    camera.createCaptureSession(listOf(imageReader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(active: CameraCaptureSession) {
                            val sessionAccepted = synchronized(lock) {
                                if (running) { session = active; true } else false
                            }
                            if (!sessionAccepted) { runCatching { active.close() }; return }
                            runCatching {
                                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(imageReader.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                }
                                active.setRepeatingRequest(request.build(), null, handler)
                            }.onFailure { stop() }
                        }
                        override fun onConfigureFailed(active: CameraCaptureSession) = stop()
                    }, handler)
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); if (device === camera) device = null }
                override fun onError(camera: CameraDevice, error: Int) { camera.close(); stop() }
            }, handler)
        }.onFailure { stop() }
    }

    private fun stop() {
        val oldSession: CameraCaptureSession?
        val oldDevice: CameraDevice?
        val oldReader: ImageReader?
        synchronized(lock) {
            if (!running) return
            running = false
            oldSession = session; session = null
            oldDevice = device; device = null
            oldReader = reader; reader = null
        }
        runCatching { oldSession?.close() }
        runCatching { oldDevice?.close() }
        runCatching { oldReader?.setOnImageAvailableListener(null, null) }
        runCatching { oldReader?.close() }
        onStopped()
    }

    override fun close() {
        stop()
        thread.quitSafely()
    }
}

/** Демонстрация экрана: MediaProjection -> JPEG‑кадры и звук экрана в медиа‑канал. */
internal class ScreenCapturer(
    context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onStopped: () -> Unit,
    private val onAudioFrame: (ByteArray) -> Unit = {},
) : Closeable {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(MediaProjectionManager::class.java)
    private val thread = HandlerThread("belka-screen").apply { start() }
    private val handler = Handler(thread.looper)
    private var projection: MediaProjection? = null
    private var display: android.hardware.display.VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var audioRecord: AudioRecord? = null
    private var lastSent = 0L
    private var lastMetricsCheck = 0L
    @Volatile private var running = false
    // stop() может прийти с UI-потока, а создание дисплея/поворот живут на
    // handler-потоке захвата: все поля жизненного цикла берём только под локом,
    // иначе stop() и createVirtualDisplay гоняются за reader/display/projection.
    private val lock = Any()
    @Volatile private var generation = 0
    private var displayGen = 0
    private var landscape = false
    private var rotateCheck: Runnable? = null
    private var createRetry: Runnable? = null
    private var orientationListener: android.view.OrientationEventListener? = null
    private var scratchAll: IntArray? = null
    private var scratchRow: IntArray? = null
    private var scratchRowBytes: ByteArray? = null
    private var lastSig: IntArray? = null
    private var lastSigSentAt = 0L

    /** Сигнатура кадра 16×9 средней яркости: статичную демку не шлём кадрами впустую. */
    private fun frameSignature(pixels: ByteBuffer, stride: Int, width: Int, height: Int): IntArray {
        val out = IntArray(144)
        for (gy in 0 until 9) {
            val y = (2 * gy + 1) * height / 18
            for (gx in 0 until 16) {
                val x = (2 * gx + 1) * width / 32
                val p = pixels.getInt(y * stride + x * 4)
                out[gy * 16 + gx] = ((p and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + ((p shr 16) and 0xFF) * 29) shr 8
            }
        }
        return out
    }

    private fun sigUnchanged(sig: IntArray): Boolean {
        val prev = lastSig ?: return false
        var diff = 0L
        for (i in sig.indices) diff += kotlin.math.abs(sig[i] - prev[i])
        return diff / sig.size <= 2
    }

    // ImageReader RGBA_8888 отдаёт байты R,G,B,A; Bitmap ARGB_8888 ждёт
    // native-порядок B,G,R,A (LE). Без свапа R<->B красное становится синим.
    private fun swapRgbInPlace(pixels: IntArray) {
        for (i in pixels.indices) {
            val v = pixels[i]
            pixels[i] = (v and 0xFF000000.toInt()) or
                (v and 0x0000FF00) or
                ((v and 0x00FF0000) ushr 16) or
                ((v and 0x000000FF) shl 16)
        }
    }

    /**
     * Размеры под ЦЕЛЕВУЮ ориентацию, а не под текущие метрики: в момент
     * срабатывания сенсора activity ещё не получила onConfigurationChanged,
     * и метрики могут быть ещё старыми — тогда пересоздание давало тот же
     * размер и поворот «не срабатывал» (или зацикливался).
     */
    private fun dimsForLandscape(targetLandscape: Boolean): Pair<Int, Int> {
        val m = appContext.resources.displayMetrics
        val longSide = maxOf(m.widthPixels, m.heightPixels).coerceAtLeast(2)
        val shortSide = minOf(m.widthPixels, m.heightPixels).coerceAtLeast(2)
        var w = if (targetLandscape) longSide else shortSide
        var h = if (targetLandscape) shortSide else longSide
        val scale = minOf(1f, 960f / w, 540f / h)
        w = (w * scale).toInt().coerceAtLeast(2)
        h = (h * scale).toInt().coerceAtLeast(2)
        if (w % 2 == 1) w -= 1
        if (h % 2 == 1) h -= 1
        return w to h
    }


    /** Создаёт ридер и виртуальный дисплей под целевую ориентацию телефона. */
    private fun createDisplayWithCurrentSize(targetLandscape: Boolean = landscape) {
        val gen = generation
        val (w, h) = dimsForLandscape(targetLandscape)
        val myDisplayGen: Int
        val imageReader: ImageReader
        synchronized(lock) {
            if (!running || gen != generation) return
            displayGen++
            myDisplayGen = displayGen
            landscape = targetLandscape
            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = imageReader
        }
        imageReader.setOnImageAvailableListener({ source ->
            val image = try {
                source.acquireLatestImage()
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            } ?: return@setOnImageAvailableListener
            var bitmap: Bitmap? = null
            try {
                // Кадр отстарого ридера (после поворота) со старыми размерами — пропускаем:
                // битмап под новые w/h с чужим буфером = краш/мусор.
                val isCurrent = synchronized(lock) {
                    running && gen == generation && source === reader && myDisplayGen == displayGen
                }
                if (!isCurrent) return@setOnImageAvailableListener
                if (image.width != w || image.height != h) return@setOnImageAvailableListener
                val now = android.os.SystemClock.elapsedRealtime()
                if (!running || now - lastSent < 100) return@setOnImageAvailableListener
                lastSent = now
                // Фолбэк повтора ориентации: на части устройств OrientationEventListener
                // молчит (canDetectOrientation=false) или шлёт одно событие. Раз в 700 мс
                // сверяем метрики дисплея с текущей ориентацией захвата.
                if (now - lastMetricsCheck > 700) {
                    lastMetricsCheck = now
                    val m = appContext.resources.displayMetrics
                    if (m.widthPixels > 0 && m.heightPixels > 0) {
                        val metricsLandscape = m.widthPixels > m.heightPixels
                        val cur = synchronized(lock) { landscape }
                        if (metricsLandscape != cur) scheduleOrientationCheck()
                    }
                }
                val plane = image.planes[0]
                val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val sig = frameSignature(buffer, plane.rowStride, w, h)
                if (sigUnchanged(sig) && now - lastSigSentAt < 900) return@setOnImageAvailableListener
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap = bmp
                if (plane.rowStride == w * 4) {
                    buffer.rewind()
                    val pixels = scratchAll?.takeIf { it.size == w * h }
                        ?: IntArray(w * h).also { scratchAll = it }
                    buffer.asIntBuffer().get(pixels)
                    swapRgbInPlace(pixels)
                    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
                } else {
                    val rowStride = plane.rowStride
                    val rowBytes = scratchRowBytes?.takeIf { it.size >= rowStride }
                        ?: ByteArray(rowStride).also { scratchRowBytes = it }
                    val pixels = scratchRow?.takeIf { it.size == w }
                        ?: IntArray(w).also { scratchRow = it }
                    for (y in 0 until h) {
                        buffer.position(y * rowStride)
                        buffer.get(rowBytes, 0, rowStride)
                        ByteBuffer.wrap(rowBytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(pixels)
                        swapRgbInPlace(pixels)
                        bmp.setPixels(pixels, 0, w, 0, y, w, 1)
                    }
                }
                val jpeg = bmp.toJpeg()
                if (jpeg != null) {
                    val stillCurrent = synchronized(lock) {
                        running && gen == generation && source === reader && myDisplayGen == displayGen
                    }
                    if (stillCurrent) {
                        lastSig = sig
                        lastSigSentAt = now
                        onFrame(jpeg)
                    }
                }
            } catch (_: Exception) {
                // Битый/устаревший кадр посреди пересоздания дисплея — просто пропускаем.
            } catch (_: OutOfMemoryError) {
                // Кадр не влез в память посреди пересоздания — пропускаем, не падаем.
            } finally {
                runCatching { bitmap?.recycle() }
                runCatching { image.close() }
            }
        }, handler)
        attemptCreateDisplay(imageReader, w, h, gen, myDisplayGen, 0)
    }

    /**
     * Создание виртуального дисплея с повторами: release() старого дисплея
     * асинхронен, и мгновенное пересоздание на том же токене проекции иногда
     * падает. Раньше был один повтор — второй поворот подряд убивал демку
     * (retry держал старый закрытый ридер и честно вызывал stop()).
     * Повтор теперь валиден только для своего поколения дисплея.
     */
    private fun attemptCreateDisplay(
        readerForDisplay: ImageReader, w: Int, h: Int, gen: Int, myDisplayGen: Int, attempt: Int,
    ) {
        val proj: MediaProjection?
        synchronized(lock) {
            if (!running || gen != generation || myDisplayGen != displayGen) return
            proj = projection
        }
        if (proj == null) return
        val created = runCatching {
            proj.createVirtualDisplay(
                "BelkaScreen", w, h, appContext.resources.displayMetrics.densityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                readerForDisplay.surface, null, handler,
            )
        }.getOrNull()
        if (created != null) {
            val accepted = synchronized(lock) {
                if (running && gen == generation && myDisplayGen == displayGen && reader === readerForDisplay) {
                    display = created
                    true
                } else false
            }
            if (!accepted) runCatching { created.release() }
            return
        }
        if (attempt >= 6) {
            val stillCurrent = synchronized(lock) {
                running && gen == generation && myDisplayGen == displayGen
            }
            if (stillCurrent) stop()
            return
        }
        val retry = Runnable { attemptCreateDisplay(readerForDisplay, w, h, gen, myDisplayGen, attempt + 1) }
        synchronized(lock) {
            if (running && gen == generation && myDisplayGen == displayGen) createRetry = retry
        }
        handler.postDelayed(retry, 180)
    }

    /**
     * Фактический поворот ДИСПЛЕЯ, а не сенсора. При включённом локе ориентации
     * системы телефон физически повёрнут, но дисплей остаётся портретным:
     * ориентация по сенсору спорила с метриками, дисплей пересоздавался туда-сюда
     * каждые ~700 мс, и собеседник видел чёрную/рваную демку. Решение — только
     * по getRotation() в момент срабатывания проверки.
     */
    private fun displayLandscape(): Boolean = runCatching {
        val dm = appContext.getSystemService(android.hardware.display.DisplayManager::class.java)
        val rotation = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation
            ?: android.view.Surface.ROTATION_0
        rotation == android.view.Surface.ROTATION_90 || rotation == android.view.Surface.ROTATION_270
    }.getOrDefault(appContext.resources.displayMetrics.let { it.widthPixels > it.heightPixels })

    /** Проверка поворота — по таймеру handler-а, цель читаем из дисплея в момент срабатывания. */
    private fun scheduleOrientationCheck(delayMs: Long = 350) {
        val gen = generation
        rotateCheck?.let { handler.removeCallbacks(it) }
        val check = Runnable {
            val targetLandscape = displayLandscape()
            val should = synchronized(lock) {
                running && gen == generation && landscape != targetLandscape
            }
            if (should) recreateForOrientation(targetLandscape)
        }
        rotateCheck = check
        handler.postDelayed(check, delayMs)
    }

    /** Пересоздание дисплея под новую ориентацию на том же токене (handler-поток). */
    private fun recreateForOrientation(targetLandscape: Boolean) {
        val gen = generation
        val oldReader: ImageReader?
        val oldDisplay: android.hardware.display.VirtualDisplay?
        synchronized(lock) {
            if (!running || gen != generation || landscape == targetLandscape) return
            displayGen++
            oldReader = reader; reader = null
            oldDisplay = display; display = null
        }
        rotateCheck?.let { handler.removeCallbacks(it) }
        createRetry?.let { handler.removeCallbacks(it) }
        runCatching { oldReader?.setOnImageAvailableListener(null, null) }
        runCatching { oldDisplay?.release() }
        runCatching { oldReader?.close() }
        handler.postDelayed({
            val alive = synchronized(lock) { running && gen == generation }
            if (alive) createDisplayWithCurrentSize(targetLandscape)
        }, 120)
    }

    /**
     * Смена ориентации телефона во время демонстрации (вызывается на handler-потоке).
     * Раньше требовалось ВТОРОЕ событие сенсора после 400 мс — если телефон замирал
     * в новой ориентации, сенсор молчал, и поворот не обрабатывался никогда.
     * Теперь первое событие ставит таймер проверки на 350 мс.
     */
    private fun handleOrientation(orientation: Int) {
        if (!running || orientation == android.view.OrientationEventListener.ORIENTATION_UNKNOWN) return
        // Сенсор — только триггер «телефон повернули»: сама проверка через 350 мс
        // спросит фактический поворот дисплея (при локе ориентации он не меняется,
        // и пересоздавать дисплей не нужно — демка не чернеет и не дёргается).
        scheduleOrientationCheck()
    }

    fun start(resultCode: Int, data: Intent) {
        if (running) return
        synchronized(lock) {
            if (running) return
            running = true
            generation++
            displayGen = 0
        }
        val proj = manager.getMediaProjection(resultCode, data)
        synchronized(lock) { projection = proj }
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stop()
        }, handler)
        val m = appContext.resources.displayMetrics
        createDisplayWithCurrentSize(m.widthPixels > m.heightPixels)
        // Поворот телефона во время демонстрации: виртуальный дисплей
        // пересоздаётся с новыми размерами, иначе собеседник видит картинку
        // боком с пустыми полями и теряет площадь экрана.
        val listener = object : android.view.OrientationEventListener(
            appContext, android.hardware.SensorManager.SENSOR_DELAY_NORMAL,
        ) {
            override fun onOrientationChanged(orientation: Int) {
                // Колбэки сенсора приходят не на нашем handler-потоке — пересоздание
                // дисплея делаем строго на handler-е захвата.
                handler.post { handleOrientation(orientation) }
            }
        }
        orientationListener = listener
        if (listener.canDetectOrientation()) listener.enable()
        startScreenAudio(proj)
    }

    /** Звук экрана через AudioPlaybackCapture: те же кадры 24 кГц, что у микрофона. */
    private fun startScreenAudio(proj: MediaProjection) {
        // Весь захват звука — в фоне: его инициализация на части устройств
        // медленная и не должна тормозить старт видеозахвата.
        val gen = generation
        thread(name = "belka-screen-audio-start") { startScreenAudioBlocking(proj, gen) }
    }

    private fun startScreenAudioBlocking(proj: MediaProjection, gen: Int) {
        // Раньше: stop() с UI-потока отпускал record, пока аудио-поток сидел в
        // blocking read, а его init-поток мог назначить record уже ПОСЛЕ stop().
        // Теперь stop() только останавливает record (разблокируя read), а
        // отпускает его владелец-поток в finally; init-поток сверяется с поколением.
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val min = AudioRecord.getMinBufferSize(24000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return
            val record = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min, 480 * 2 * 4))
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return
            }
            val accepted = synchronized(lock) {
                if (running && gen == generation) { audioRecord = record; true } else false
            }
            if (!accepted) { runCatching { record.release() }; return }
            thread(name = "belka-screen-audio") {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    val samples = ShortArray(480)
                    runCatching { record.startRecording() }.onFailure { return@thread }
                    var lastLoudMs = 0L
                    var lastSentMs = 0L
                    while (running && gen == generation) {
                        var filled = 0
                        while (running && gen == generation && filled < samples.size) {
                            val read = record.read(samples, filled, samples.size - filled, AudioRecord.READ_BLOCKING)
                            if (read <= 0) return@thread
                            filled += read
                        }
                        if (!running || gen != generation) return@thread
                        // Тот же VAD-гейт, что у микрофона: тихая демка не гоняет 48 КБ/с впустую.
                        var peak = 0
                        for (sample in samples) {
                            val a = if (sample < 0) -sample.toInt() else sample.toInt()
                            if (a > peak) peak = a
                        }
                        val gateNow = android.os.SystemClock.elapsedRealtime()
                        val loud = peak >= 300
                        if (loud) lastLoudMs = gateNow
                        if (!loud && gateNow - lastLoudMs > 250 && gateNow - lastSentMs < 240) continue
                        lastSentMs = gateNow
                        val bytes = ByteArray(480 * 2)
                        // Keepalive тишины: слабый шум микрофона давал «ц-ц-ц»
                        // у получателей на границе пакетов.
                        if (loud) ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
                        onAudioFrame(bytes)
                    }
                } catch (_: Exception) {
                    // stop() отпустил record под read — поток просто завершается.
                } catch (_: OutOfMemoryError) {
                    // Звук умирает, видео и звонок живут.
                } finally {
                    runCatching { record.stop() }
                    runCatching { record.release() }
                    synchronized(lock) { if (audioRecord === record) audioRecord = null }
                }
            }
        } catch (_: Exception) {
            // Нет AudioPlaybackCapture на устройстве — демка остаётся без звука.
        } catch (_: OutOfMemoryError) {
            // Нехватка памяти при старте звука экрана — демка остаётся без звука.
        }
    }

    private fun stop() {
        val oldReader: ImageReader?
        val oldDisplay: android.hardware.display.VirtualDisplay?
        val record: AudioRecord?
        val proj: MediaProjection?
        val listener: android.view.OrientationEventListener?
        synchronized(lock) {
            if (!running) return
            running = false
            generation++
            displayGen++
            oldReader = reader; reader = null
            oldDisplay = display; display = null
            record = audioRecord; audioRecord = null
            proj = projection; projection = null
            listener = orientationListener; orientationListener = null
        }
        rotateCheck?.let { handler.removeCallbacks(it) }
        createRetry?.let { handler.removeCallbacks(it) }
        runCatching { listener?.disable() }
        runCatching { oldReader?.setOnImageAvailableListener(null, null) }
        runCatching { oldDisplay?.release() }
        runCatching { oldReader?.close() }
        // record только останавливаем: отпускает его аудио-поток в finally,
        // иначе release() под blocking read на части устройств бросает в потоке.
        runCatching { record?.stop() }
        runCatching { proj?.stop() }
        onStopped()
    }

    override fun close() {
        stop()
        thread.quitSafely()
    }
}
