package space.djparkour.belka

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.audiofx.AutomaticGainControl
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
        private var stableFrames = 0
        private var lastSample = 0
        private var recovering = true
        @Synchronized fun put(frame: ShortArray) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastArrival > 0L) {
                val gap = now - lastArrival
                if (gap > 500L) {
                    // После долгого обрыва начинаем с чистого предбуфера.
                    target = PRIME
                    frames.clear()
                    primed = false
                    stableFrames = 0
                } else if (gap > 45L) {
                    target = maxOf(target, ((gap / 20L).toInt() + 2).coerceIn(PRIME, MAX_QUEUE - 2))
                    stableFrames = 0
                } else if (gap <= 28L) {
                    if (++stableFrames >= 50) { target = maxOf(PRIME, target - 1); stableFrames = 0 }
                } else stableFrames = 0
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
            if (!primed && frames.size < target && (frames.isEmpty() || now - frames.first().at < target * 20L)) {
                recovering = true
                if (lastSample == 0) return null
                val tail = ShortArray(FRAME) { i -> if (i < 192) (lastSample * (192 - i) / 192).toShort() else 0 }
                lastSample = 0
                recovering = true
                return tail
            }
            primed = true
            val samples = frames.pollFirst()?.samples ?: return null
            if (recovering) {
                for (i in 0 until 192) samples[i] = (samples[i].toInt() * (i + 1) / 192).toShort()
                recovering = false
            }
            lastSample = samples.last().toInt()
            return samples
        }
        @Synchronized fun reset() { frames.clear(); primed = false; lastArrival = 0L; target = PRIME; stableFrames = 0; lastSample = 0; recovering = true }
    }
    private val sources = ConcurrentHashMap<Long, JitterQueue>()
    private val sourceVolumes = ConcurrentHashMap<Long, Float>()
    private val sourceMuted = ConcurrentSkipListSet<Long>()
    @Volatile private var running = true
    @Volatile private var record: AudioRecord? = null
    @Volatile private var outputDevice: AudioTrack? = null
    @Volatile private var microphoneRequested = false
    @Volatile private var lastFailure = 0L
    @Synchronized private fun reportFailure() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastFailure == 0L || now - lastFailure >= 30_000L) { lastFailure = now; failure() }
    }
    @Volatile var muted = false
    @Volatile var deafened = false
    private val playback = thread(name = "belka-audio-playback") { play() }

    fun receive(source: Long, frame: ByteArray) {
        if (!running || frame.size != FRAME * 2 || deafened) return
        val samples = ShortArray(FRAME)
        ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        sources.computeIfAbsent(source) { JitterQueue() }.put(samples)
    }

    fun remove(source: Long) { sources.remove(source); sourceVolumes.remove(source); sourceMuted.remove(source) }

    /** Сброс после смены тикета/переподключения: старые кадры не проигрываем. */
    fun reset() { sources.values.forEach { it.reset() }; sources.clear() }
    fun sourceVolume(source: Long, volume: Float) { sourceVolumes[source] = volume.coerceIn(0f, 1f) }
    fun sourceMuted(source: Long, value: Boolean) { if (value) sourceMuted.add(source) else sourceMuted.remove(source) }

    @SuppressLint("MissingPermission")
    @Synchronized fun microphone() {
        microphoneRequested = true
        if (!running || record != null) return
        val device = sequenceOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            .flatMap { source -> sequenceOf(48000, 44100, 24000).map { source to it } }.mapNotNull { (source, rate) ->
            val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) null else runCatching {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, rate / 50 * 2 * 4)).let {
                    if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null }
                }
            }.getOrNull()
        }.firstOrNull()
        if (device == null) { reportFailure(); return }
        record = device
        thread(name = "belka-audio-microphone") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val echo = runCatching { AcousticEchoCanceler.create(device.audioSessionId)?.apply { enabled = true } }.getOrNull()
            val noise = runCatching { NoiseSuppressor.create(device.audioSessionId)?.apply { enabled = false } }.getOrNull()
            val gain = runCatching { AutomaticGainControl.create(device.audioSessionId)?.apply { enabled = false } }.getOrNull()
            var noiseGain = 1f
            var voiceGain = 1f
            var appliedGain = 1f
            var noiseFloor = 16f
            var lastRms = 0f
            var stationaryFrames = 0
            var lastVoiceMs = 0L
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
                    // Update the speaking indicator from the normalized PCM below.
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    if (!running || muted || deafened) {
                        remaining = rate.toLong()
                        integral = 0L
                        pending.clear()
                        voiceGain = 1f
                        appliedGain = 1f
                        lastVoiceMs = 0L
                        if (speakingState) { speakingState = false; onSpeaking(false) }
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
                        val samples = ShortArray(FRAME) { pending.removeFirst() }
                        val rms = kotlin.math.sqrt(samples.sumOf { it.toDouble() * it } / FRAME).toFloat()
                        stationaryFrames = if (rms < 200f && kotlin.math.abs(rms - lastRms) < maxOf(12f, rms * 0.1f)) {
                            minOf(50, stationaryFrames + 1)
                        } else 0
                        lastRms = rms
                        if (rms < noiseFloor * 1.8f || rms < 8f || stationaryFrames >= 15) {
                            noiseFloor += (rms.coerceIn(4f, 140f) - noiseFloor) * 0.04f
                        }
                        val onset = maxOf(12f, noiseFloor * 1.6f)
                        val t = ((rms - onset) / maxOf(15f, noiseFloor * 2f)).coerceIn(0f, 1f)
                        val speech = t * t * (3f - 2f * t)
                        val target = (0.18f + 0.82f * speech)
                        val nextNoise = noiseGain + (target - noiseGain) * if (target > noiseGain) 0.4f else 0.04f
                        val wanted = if (speech > 0f) (2600f / maxOf(1f, rms)).coerceIn(0.35f, 16f) else 1f
                        voiceGain += (wanted - voiceGain) * if (wanted > voiceGain) 0.2f else 0.35f
                        val nextGain = 1f + (voiceGain - 1f) * speech
                        var normalizedPeak = 0
                        for (i in samples.indices) {
                            val alpha = (i + 1).toFloat() / FRAME
                            val noiseScale = noiseGain + (nextNoise - noiseGain) * alpha
                            val boost = appliedGain + (nextGain - appliedGain) * alpha
                            var value = samples[i] * noiseScale * boost
                            val magnitude = kotlin.math.abs(value)
                            if (magnitude > 24000f) {
                                val excess = magnitude - 24000f
                                value = kotlin.math.sign(value) * (24000f + 6000f * excess / (6000f + excess))
                            }
                            val normalized = kotlin.math.round(value).toInt()
                            normalizedPeak = maxOf(normalizedPeak, kotlin.math.abs(normalized))
                            packet.putShort(normalized.toShort())
                        }
                        noiseGain = nextNoise
                        appliedGain = nextGain
                        // VAD only updates the speaking indicator; preserve the audio clock.
                        val active = running && !muted && !deafened
                        if (active && normalizedPeak > 220) lastVoiceMs = nowMs
                        val speakingNow = active && nowMs - lastVoiceMs < 350
                        if (speakingNow != speakingState) {
                            speakingState = speakingNow
                            onSpeaking(speakingNow)
                        }
                        if (active) send(packet.array())
                    }
                }
            } catch (_: RuntimeException) {
                if (running) reportFailure()
            } finally {
                echo?.release()
                noise?.release()
                gain?.release()
                synchronized(this) {
                    if (record === device) record = null
                    runCatching { device.stop() }
                    device.release()
                }
                if (running && microphoneRequested) {
                    Thread.sleep(800)
                    if (running) microphone()
                }
            }
        }
    }

    private fun play() {
        while (running) {
            playOnce()
            if (running) try { Thread.sleep(800) } catch (_: InterruptedException) { return }
        }
    }

    private fun playOnce() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val mixed = IntArray(FRAME)
        // Builder.build() не бросает исключение для неподдерживаемой
        // комбинации на части устройств, а возвращает трек в состоянии
        // STATE_UNINITIALIZED. Такой трек надо отбросить и попробовать
        // следующую частоту, иначе исходящий звук работает, а входящий
        // умирает сразу, хотя микрофон живёт своим путём.
        var device: AudioTrack? = null
        for (rate in sequenceOf(48000, 44100, 24000)) {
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
        if (device == null) { reportFailure(); return }
        outputDevice = device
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
            if (running) reportFailure()
        } finally {
            if (outputDevice === device) outputDevice = null
            runCatching { device.stop() }
            device.release()
        }
    }

    @Synchronized override fun close() {
        running = false
        microphoneRequested = false
        runCatching { record?.stop() }
        runCatching { outputDevice?.pause(); outputDevice?.flush(); outputDevice?.stop() }
        sources.clear()
        sourceVolumes.clear()
        sourceMuted.clear()
    }
}
