package space.djparkour.belka

import android.content.Context
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SdpObserver
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.Closeable

/**
 * Экспериментальный WebRTC-приёмник Belka. sources: звук с ПК идёт P2P через
 * PeerConnection; сигналинг (SDP/ICE) ходит по уже существующему серверному
 * событию voice_signal. Если WebRTC не поднялся, звонок продолжается через
 * websocket-релей — без потери звука.
 */
internal class RtcAudio(
    context: Context,
    iceServers: JSONObject,
    private val signal: (Long, JSONObject) -> Unit,
    private val onRemote: (Long, Boolean) -> Unit,
) : Closeable {
    private val factory: PeerConnectionFactory
    private val peers = mutableMapOf<Long, PeerConnection>()
    private val remotes = mutableMapOf<Long, AudioTrack>()
    // ICE может прийти раньше SDP — буферизуем и применяем после remote description.
    private val pendingIce = mutableMapOf<Long, MutableList<IceCandidate>>()
    private val config: PeerConnection.RTCConfiguration

    init {
        android.util.Log.d("belka-rtc", "init webrtc receiver")
        runCatching { System.loadLibrary("jingle_peerconnection_so") }
            .onFailure { android.util.Log.w("belka-rtc", "native load failed: ${it.message}") }
        runCatching {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .createInitializationOptions(),
            )
        }
        val adm = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
        val servers = iceServers.optJSONArray("iceServers")
        val list = mutableListOf<PeerConnection.IceServer>()
        if (servers != null) {
            for (i in 0 until servers.length()) {
                val row = servers.optJSONObject(i) ?: continue
                val urls = row.optJSONArray("urls")
                val values = mutableListOf<String>()
                if (urls != null) for (u in 0 until urls.length()) urls.optString(u).takeIf(String::isNotBlank)?.let { values.add(it) }
                row.optString("urls").takeIf(String::isNotBlank)?.let { values.add(it) }
                if (values.isEmpty()) continue
                val builder = PeerConnection.IceServer.builder(values)
                if (row.has("username")) builder.setUsername(row.optString("username"))
                if (row.has("credential")) builder.setPassword(row.optString("credential"))
                list.add(builder.createIceServer())
            }
        }
        config = PeerConnection.RTCConfiguration(list)
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        config.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    }

    private fun peer(id: Long): PeerConnection = peers.getOrPut(id) {
        factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                android.util.Log.d("belka-rtc", "ice $id: $state")
                if (state == PeerConnection.IceConnectionState.CONNECTED ||
                    state == PeerConnection.IceConnectionState.COMPLETED) {
                    onRemote(id, true)
                } else if (state == PeerConnection.IceConnectionState.FAILED ||
                    state == PeerConnection.IceConnectionState.DISCONNECTED) {
                    onRemote(id, false)
                    if (state == PeerConnection.IceConnectionState.FAILED) remove(id)
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                val body = JSONObject().apply {
                    put("sdpMid", candidate.sdpMid)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                    put("candidate", candidate.sdp)
                }
                signal(id, JSONObject().put("ice", body))
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
            override fun onDataChannel(channel: org.webrtc.DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {
                val track = receiver?.track() as? AudioTrack ?: return
                track.setEnabled(true)
                remotes[id] = track
                android.util.Log.d("belka-rtc", "remote audio track from $id enabled")
                onRemote(id, true)
            }
        })!!.also { connection ->
            connection.addTransceiver(
                org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
            )
        }
    }

    /** Кто с большим id создаёт offer — то же правило, что и в вебе. */
    fun onRoster(ids: Collection<Long>, myId: Long) {
        for (id in ids) {
            if (id == myId) continue
            val connection = peer(id)
            if (myId > id && connection.localDescription == null) {
                android.util.Log.d("belka-rtc", "creating offer to $id")
                connection.createOffer(object : SimpleSdp() {
                    override fun onCreateSuccess(description: SessionDescription?) {
                        if (description == null) return
                        connection.setLocalDescription(object : SimpleSdp() {}, description)
                        signal(id, JSONObject()
                            .put("sdp", JSONObject().apply {
                                put("type", description.type.canonicalForm())
                                put("sdp", description.description)
                            })
                            // Микрофон Android идёт через WS-релей, RTC только
                            // принимает: web не должен глушить рабочий релей.
                            .put("caps", JSONObject().put("send", false).put("recv", true)))
                    }
                }, MediaConstraints())
            }
        }
    }

    /** @param from id отправителя сигнала; @param payload объект "rtc" из voice_signal. */
    fun onSignal(from: Long, payload: JSONObject) {
        val connection = peer(from)
        android.util.Log.d("belka-rtc", "signal from $from: ${payload.keys().asSequence().firstOrNull()}")
        val sdp = payload.optJSONObject("sdp")
        if (sdp != null) {
            val description = SessionDescription(
                SessionDescription.Type.fromCanonicalForm(sdp.optString("type", "offer")),
                sdp.optString("sdp"),
            )
            connection.setRemoteDescription(object : SimpleSdp() {
                override fun onSetSuccess() {
                    for (candidate in pendingIce.remove(from).orEmpty()) connection.addIceCandidate(candidate)
                    if (description.type == SessionDescription.Type.OFFER) {
                        connection.createAnswer(object : SimpleSdp() {
                            override fun onCreateSuccess(answer: SessionDescription?) {
                                if (answer == null) return
                                connection.setLocalDescription(object : SimpleSdp() {}, answer)
                                signal(from, JSONObject().put("sdp", JSONObject().apply {
                                    put("type", answer.type.canonicalForm())
                                    put("sdp", answer.description)
                                }))
                            }
                        }, MediaConstraints())
                    }
                }
            }, description)
        }
        val ice = payload.optJSONObject("ice")
        if (ice != null) {
            val candidate = IceCandidate(
                ice.optString("sdpMid"), ice.optInt("sdpMLineIndex"), ice.optString("candidate"),
            )
            if (connection.remoteDescription == null) {
                pendingIce.getOrPut(from) { mutableListOf() }.add(candidate)
            } else {
                connection.addIceCandidate(candidate)
            }
        }
    }

    fun remove(id: Long) {
        peers.remove(id)?.close()
        remotes.remove(id)?.setEnabled(false)
        pendingIce.remove(id)
        onRemote(id, false)
    }

    private abstract class SimpleSdp : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    override fun close() {
        for (connection in peers.values) connection.close()
        peers.clear()
        remotes.clear()
        pendingIce.clear()
        factory.dispose()
    }
}
