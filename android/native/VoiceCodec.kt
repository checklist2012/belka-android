// Independent 20 ms IMA ADPCM frames.
package space.djparkour.belka
import java.nio.ByteBuffer
import java.nio.ByteOrder
internal object VoiceCodec {
    private val steps=intArrayOf(7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767)
    private val changes=intArrayOf(-1,-1,-1,-1,2,4,6,8)
    private class State(var predictor:Int,var index:Int) {
        fun advance(code:Int) {
            val step=steps[index]
            val diff=(step shr 3)+(if(code and 4 != 0) step else 0)+(if(code and 2 != 0) step shr 1 else 0)+(if(code and 1 != 0) step shr 2 else 0)
            predictor=(predictor+(if(code and 8 != 0) -diff else diff)).coerceIn(-32768,32767)
            index=(index+changes[code and 7]).coerceIn(0,88)
        }
    }
    fun encode(pcm:ByteArray,kind:Int,highQuality:Boolean = true):ByteArray {
        val src=ShortArray(480)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(src)
        val n=if(kind==0 && !highQuality) 240 else 480
        fun sample(i:Int)=if(n==240) (src[2*i].toInt()+src[2*i+1].toInt())/2 else src[i].toInt()
        var index=0
        val maxDiff=(1..7).maxOf { kotlin.math.abs(sample(it)-sample(it-1)) }
        while(index<88 && steps[index]*2<maxDiff) index++
        val state=State(sample(0),index)
        val out=ByteArray(4+n/2)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putShort(state.predictor.toShort())
        out[2]=index.toByte()
        for(i in 1 until n) {
            var delta=sample(i)-state.predictor
            var code=0
            if(delta<0) {code=8;delta=-delta}
            val step=steps[state.index]
            if(delta>=step) {code=code or 4;delta-=step}
            if(delta >= (step shr 1)) {code=code or 2;delta -= (step shr 1)}
            if(delta >= (step shr 2)) code=code or 1
            state.advance(code)
            val pos=4+(i-1)/2
            out[pos]=(out[pos].toInt() or (code shl (((i-1)%2)*4))).toByte()
        }
        return out
    }
    fun decode(bytes:ByteArray,kind:Int):ByteArray? {
        val n=if(kind==0 && bytes.size==124) 240 else 480
        if(bytes.size!=4+n/2 || bytes[2].toInt() !in 0..88 || bytes[3].toInt()!=0) return null
        val state=State(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).short.toInt(),bytes[2].toInt())
        val src=ShortArray(n);src[0]=state.predictor.toShort()
        for(i in 1 until n) {
            state.advance((bytes[4+(i-1)/2].toInt() shr (((i-1)%2)*4)) and 15)
            src[i]=state.predictor.toShort()
        }
        val out=ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN)
        for(i in 0 until n) {
            out.putShort(src[i])
            if(n==240) out.putShort(((src[i].toInt()+src[minOf(i+1,n-1)].toInt())/2).toShort())
        }
        return out.array()
    }
}
