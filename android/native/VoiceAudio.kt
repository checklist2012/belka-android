package space.djparkour.belka

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListSet
import kotlin.concurrent.thread

/** Network packets are always mono, PCM16 LE, 24 kHz, exactly 20 ms. */
internal class VoiceAudio(private val send: (ByteArray) -> Unit, private val failure: () -> Unit, private val onSpeaking: (Boolean) -> Unit = {}) : Closeable {
    private companion object {
        const val WIRE_RATE = 24000
        const val FRAME = 480
        const val PRIME = 3
        const val MAX_QUEUE = 18
        const val MAX_AGE_MS = 650L
    }
    private data class Frame(val samples: ShortArray, val at: Long)

    private class JitterQueue {
        private val frames = ArrayDeque<Frame>()
        private var primed = false
        private var lastArrival = 0L
        // Адаптивный предбуфер: 60 мс на хорошей сети, до ~320 мс при джиттере.
        private var target = PRIME
        @Synchronized fun put(frame: ShortArray) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastArrival > 0L) {
                val gap = now - lastArrival
                if (gap > 500L) {
                    // После долгого обрыва начинаем с чистого предбуфера.
                    target = PRIME
                } else if (gap > 45L) {
                    target = maxOf(target, ((gap / 20L).toInt() + 2).coerceIn(PRIME, MAX_QUEUE - 2))
                } else if (gap <= 26L && target > PRIME) {
                    target -= 1
                }
            }
            lastArrival = now
            // Раньше просроченные кадры лежали в очереди и после обрыва
            // проигрывались пачкой — отсюда «телепорт» речи на 5–7 секунд.
            while (frames.isNotEmpty() && now - frames.first().at > MAX_AGE_MS) frames.removeFirst()
            if (frames.size >= MAX_QUEUE) frames.removeFirst()
            frames.addLast(Frame(frame, now))
        }
        @Synchronized fun next(): ShortArray? {
            val now = android.os.SystemClock.elapsedRealtime()
            while (frames.isNotEmpty() && now - frames.first().at > MAX_AGE_MS) {
                frames.removeFirst()
                primed = false
            }
            if (frames.isEmpty()) primed = false
            if (!primed && frames.size < target) return null
            primed = true
            return frames.pollFirst()?.samples
        }
        @Synchronized fun reset() { frames.clear(); primed = false; lastArrival = 0L; target = PRIME }
    }
    private val sources = ConcurrentHashMap<Long, JitterQueue>()
    private val sourceVolumes = ConcurrentHashMap<Long, Float>()
    private val sourceMuted = ConcurrentSkipListSet<Long>()
    @Volatile private var running = true
    @Volatile private var record: AudioRecord? = null
    @Volatile var muted = false
    @Volatile var deafened = false
    private val playback = thread(name = "belka-audio-playback") { play() }

    fun receive(source: Long, frame: ByteArray) {
        if (!running || frame.size != FRAME * 2 || deafened) return
        val samples = ShortArray(FRAME)
        ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        sources.computeIfAbsent(source) { JitterQueue() }.put(samples)
    }

    fun remove(source: Long) { sources.remove(source) }

    /** Сброс после смены тикета/переподключения: старые кадры не проигрываем. */
    fun reset() { sources.values.forEach { it.reset() }; sources.clear() }
    fun sourceVolume(source: Long, volume: Float) { sourceVolumes[source] = volume.coerceIn(0f, 1f) }
    fun sourceMuted(source: Long, value: Boolean) { if (value) sourceMuted.add(source) else sourceMuted.remove(source) }

    @SuppressLint("MissingPermission")
    @Synchronized fun microphone() {
        if (!running || record != null) return
        val device = sequenceOf(48000, 44100).mapNotNull { rate ->
            val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) null else runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, rate / 50 * 2 * 4)).let {
                    if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null }
                }
            }.getOrNull()
        }.firstOrNull()
        if (device == null) { failure(); return }
        record = device
        thread(name = "belka-audio-microphone") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val echo = runCatching { AcousticEchoCanceler.create(device.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = runCatching { NoiseSuppressor.create(device.audioSessionId)?.apply { enabled = true } }.getOrNull()
            var lastVoiceMs = 0L
            var lastLoudMs = 0L
            var lastSentMs = 0L
            var speakingState = false
            try {
                device.startRecording()
                val rate = device.sampleRate
                val input = ShortArray(rate / 50)
                // Дробный остаток ресемплинга живёт между чанками, как в
                // веб-ворклете: раньше на 44,1 кГц каждый чанк терял хвост
                // последнего сэмпла, кадр получался 441 вместо 480 сэмплов
                // и голос у собеседника шёл растянутым (питч вниз).
                val pending = ArrayDeque<Short>()
                var remaining = rate.toLong()
                var integral = 0L
                while (running) {
                    var filled = 0
                    while (running && filled < input.size) {
                        val read = device.read(input, filled, input.size - filled, AudioRecord.READ_BLOCKING)
                        if (read <= 0) throw IllegalStateException("AudioRecord $read")
                        filled += read
                    }
                    // Индикатор говорящего — как в веб-мониторе: уровень свежего
                    // куска, удержание 350 мс, событие только по фронту.
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    var peak = 0
                    for (i in 0 until filled) {
                        val v = input[i].toInt()
                        val a = if (v < 0) -v else v
                        if (a > peak) peak = a
                    }
                    val voiceEnabled = !muted && !deafened
                    if (voiceEnabled && peak > 1800) lastVoiceMs = nowMs
                    val speakingNow = voiceEnabled && nowMs - lastVoiceMs < 350
                    if (speakingNow != speakingState) {
                        speakingState = speakingNow
                        onSpeaking(speakingNow)
                    }
                    if (!running || muted || deafened) {
                        remaining = rate.toLong()
                        integral = 0L
                        pending.clear()
                        continue
                    }
                    for (sample in input) {
                        var weight = WIRE_RATE.toLong()
                        while (weight > 0) {
                            val used = minOf(weight, remaining)
                            integral += sample.toLong() * used
                            weight -= used
                            remaining -= used
                            if (remaining == 0L) {
                                pending.addLast((integral / rate).toShort())
                                remaining = rate.toLong()
                                integral = 0L
                            }
                        }
                    }
                    while (pending.size >= FRAME) {
                        val packet = ByteBuffer.allocate(FRAME * 2).order(ByteOrder.LITTLE_ENDIAN)
                        var peak = 0
                        repeat(FRAME) {
                            val v = pending.removeFirst()
                            val a = if (v < 0) -v.toInt() else v.toInt()
                            if (a > peak) peak = a
                            packet.putShort(v)
                        }
                        // VAD-гейт трафика: тишину не шлём пачками по 50/с на пира,
                        // только keepalive-раз в 240 мс (держит jitter-очередь живой
                        // и не добавляет задержку на первом звуке после паузы).
                        val gateNow = android.os.SystemClock.elapsedRealtime()
                        if (peak >= 300) {
                            lastLoudMs = gateNow
                            lastSentMs = gateNow
                            send(packet.array())
                        } else if (gateNow - lastLoudMs > 250 && gateNow - lastSentMs >= 240) {
                            lastSentMs = gateNow
                            // Keepalive должен быть цифровой тишиной: слабый
                            // шум микрофона давал у получателей ритмичное
                            // «ц-ц-ц-ц» раз в 240 мс на границе пакетов.
                            send(ByteArray(packet.array().size))
                        }
                    }
                }
            } catch (_: RuntimeException) {
                if (running) failure()
            } finally {
                echo?.release()
                noise?.release()
                synchronized(this) {
                    if (record === device) record = null
                    runCatching { device.stop() }
                    device.release()
                }
            }
        }
    }

    private fun play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val mixed = IntArray(FRAME)
        // Builder.build() не бросает исключение для неподдерживаемой
        // комбинации на части устройств, а возвращает трек в состоянии
        // STATE_UNINITIALIZED. Такой трек надо отбросить и попробовать
        // следующую частоту, иначе исходящий звук работает, а входящий
        // умирает сразу, хотя микрофон живёт своим путём.
        var device: AudioTrack? = null
        for (rate in sequenceOf(48000, 44100)) {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val candidate = runCatching {
                AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min, rate / 50 * 2 * 4)).build()
            }.getOrNull() ?: continue
            if (candidate.state != AudioTrack.STATE_INITIALIZED) {
                candidate.release()
                continue
            }
            try {
                candidate.play()
                device = candidate
                break
            } catch (_: RuntimeException) {
                candidate.release()
            }
        }
        if (device == null) { failure(); return }
        val rate = device.sampleRate
        val output = ShortArray(rate / 50)
        try {
            device.play()
            while (running) {
                mixed.fill(0)
                for ((user, queue) in sources) {
                    val frame = queue.next() ?: continue
                    if (user in sourceMuted) continue
                    val gain = sourceVolumes[user] ?: 1f
                    for (i in frame.indices) mixed[i] += (frame[i] * gain).toInt()
                }
                if (deafened) mixed.fill(0)
                for (i in output.indices) {
                    val position = i * WIRE_RATE
                    val at = position / rate
                    val fraction = position % rate
                    val next = minOf(at + 1, mixed.lastIndex)
                    val value = (mixed[at].toLong() * (rate - fraction) + mixed[next].toLong() * fraction) / rate
                    output[i] = value.coerceIn(-32768, 32767).toShort()
                }
                var written = 0
                while (running && written < output.size) {
                    val count = device.write(output, written, output.size - written, AudioTrack.WRITE_BLOCKING)
                    if (count < 0) throw IllegalStateException("AudioTrack $count")
                    written += count
                }
            }
        } catch (_: RuntimeException) {
            if (running) failure()
        } finally {
            runCatching { device.stop() }
            device.release()
        }
    }

    @Synchronized override fun close() {
        running = false
        runCatching { record?.stop() }
        sources.clear()
    }
}
