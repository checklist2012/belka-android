package space.djparkour.belka
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun hash(bytes: ByteArray): UInt = bytes.fold(2166136261u) { h, b ->
    (h xor (b.toInt() and 255).toUInt()) * 16777619u
}
fun main() {
    val pcm = ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN)
    repeat(480) { pcm.putShort(((it * 97) % 16000 - 8000).toShort()) }
    for (kind in listOf(0, 3)) {
        val frame = VoiceCodec.encode(pcm.array(), kind, true)
        check(hash(frame) == 0xc84db429u)
        check(hash(checkNotNull(VoiceCodec.decode(frame, kind))) == 0xfb8e4843u)
    }
    val narrow = VoiceCodec.encode(pcm.array(), 0, false)
    check(hash(narrow) == 0x048c134au)
    check(hash(checkNotNull(VoiceCodec.decode(narrow, 0))) == 0xadac7bb6u)
}
