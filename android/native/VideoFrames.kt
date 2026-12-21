package space.djparkour.belka

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import java.util.concurrent.Executors

/** One queued JPEG per source, with decoding off the media WebSocket thread. */
internal class VideoFrames : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = linkedMapOf<Long, () -> Unit>()
    private var running = false
    private var closed = false

    fun offer(key: Long, jpeg: ByteArray, current: () -> Boolean, consume: (Bitmap) -> Unit) {
        val received = SystemClock.elapsedRealtime()
        synchronized(pending) {
            if (closed) return
            if (key !in pending && pending.size >= 32) pending.remove(pending.keys.first())
            pending[key] = decode@{
                if (!current() || SystemClock.elapsedRealtime() - received >= 200) return@decode
                val bitmap = decode(jpeg) ?: return@decode
                if (current()) consume(bitmap) else bitmap.recycle()
            }
            if (!running) {
                running = true
                worker.execute { drain() }
            }
        }
    }

    private fun drain() {
        while (true) {
            val next = synchronized(pending) {
                val key = pending.keys.firstOrNull()
                if (key == null) {
                    running = false
                    return
                }
                pending.remove(key)
            }
            next?.invoke()
        }
    }

    private fun decode(jpeg: ByteArray): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            if (bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1920 ||
                bounds.outWidth * bounds.outHeight > 1920 * 1080) return null
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override fun close() {
        synchronized(pending) {
            closed = true
            pending.clear()
            worker.shutdownNow()
        }
    }
}
