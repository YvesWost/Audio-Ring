/*
 *    Audio Ring - real-time sound analysis for the scrolling string chart.
 *    Mirrors server-core/src/sound_meter.cpp so both platforms show the
 *    same curve: one point per ~33 ms with RMS loudness (dB) and dominant
 *    pitch (Hz, autocorrelation on a decimated mono history).
 */

package io.github.mkckr0.audio_share_app.service

object SoundMeter {

    data class Point(val db: Float, val pitch: Float)

    // Encoding codes follow the protobuf AudioFormat.Encoding values.
    const val ENC_FLOAT = 1
    const val ENC_S8 = 2
    const val ENC_S16 = 3
    const val ENC_S24 = 4
    const val ENC_S32 = 5

    private const val MAX_POINTS = 300   // 10 s at 30 fps
    private const val HIST_SIZE = 512    // ~64 ms at 8 kHz
    private const val SILENCE_DB = -80f

    val capture = Channel()
    val receive = Channel()

    class Channel {
        private val lock = Any()
        private val points = ArrayDeque<Point>()
        private var pending = FloatArray(0)
        private var pendingSize = 0
        private val hist = ArrayList<Float>(HIST_SIZE)
        private var rate = 0
        private var decim = 1

        fun feed(bytes: ByteArray, size: Int, encoding: Int, channels: Int, sampleRate: Int) {
            val ss = when (encoding) {
                ENC_FLOAT, ENC_S32 -> 4
                ENC_S16 -> 2
                ENC_S24 -> 3
                ENC_S8 -> 1
                else -> 0
            }
            if (ss == 0 || channels <= 0 || sampleRate <= 0) return
            val frameBytes = ss * channels
            val frames = size / frameBytes
            if (frames == 0) return

            synchronized(lock) {
                if (sampleRate != rate) {
                    rate = sampleRate
                    decim = maxOf(1, sampleRate / 8000)
                    pendingSize = 0
                    hist.clear()
                }
                val hop = maxOf(1, sampleRate / 30)
                if (pending.size < hop * 5) {
                    pending = FloatArray(hop * 5)
                }

                var groupSum = 0f
                var groupN = 0
                for (i in 0 until frames) {
                    var mono = 0f
                    for (c in 0 until channels) {
                        mono += readSample(bytes, i * frameBytes + c * ss, encoding)
                    }
                    mono /= channels
                    if (pendingSize < pending.size) {
                        pending[pendingSize++] = mono
                    }
                    groupSum += mono
                    if (++groupN == decim) {
                        hist.add(groupSum / decim)
                        groupSum = 0f
                        groupN = 0
                    }
                }
                while (hist.size > HIST_SIZE) {
                    hist.removeAt(0)
                }

                while (pendingSize >= hop) {
                    analyzeHop(hop)
                    System.arraycopy(pending, hop, pending, 0, pendingSize - hop)
                    pendingSize -= hop
                }
            }
        }

        fun snapshot(maxPoints: Int): List<Point> {
            synchronized(lock) {
                val from = maxOf(0, points.size - maxPoints)
                return points.toList().subList(from, points.size)
            }
        }

        fun reset() {
            synchronized(lock) {
                points.clear()
                pendingSize = 0
                hist.clear()
            }
        }

        private fun analyzeHop(hop: Int) {
            var sum = 0.0
            for (i in 0 until hop) {
                val v = pending[i].toDouble()
                sum += v * v
            }
            val rms = kotlin.math.sqrt(sum / hop).toFloat()
            var db = 20f * kotlin.math.log10(rms + 1e-9f)
            db = db.coerceIn(SILENCE_DB, 0f)
            val pitch = if (db > -55f) detectPitch() else 0f
            points.addLast(Point(db, pitch))
            if (points.size > MAX_POINTS) {
                points.removeFirst()
            }
        }

        private fun detectPitch(): Float {
            val n = hist.size
            if (n < HIST_SIZE / 2 || rate <= 0) return 0f
            val drate = rate.toFloat() / decim
            val minLag = maxOf(2, (drate / 1200f).toInt())
            val maxLag = minOf(n / 2, (drate / 60f).toInt())
            if (maxLag <= minLag) return 0f

            var e0 = 0.0
            for (i in 0 until n) {
                val v = hist[i].toDouble()
                e0 += v * v
            }
            if (e0 <= 1e-9) return 0f

            var bestScore = 0f
            var bestLag = 0
            for (lag in minLag..maxLag) {
                var corr = 0.0
                var el = 0.0
                val count = n - lag
                for (i in 0 until count) {
                    val a = hist[i].toDouble()
                    val b = hist[i + lag].toDouble()
                    corr += a * b
                    el += b * b
                }
                val score = (corr / kotlin.math.sqrt(e0 * el + 1e-12)).toFloat()
                if (score > bestScore) {
                    bestScore = score
                    bestLag = lag
                }
            }
            if (bestScore < 0.35f || bestLag == 0) return 0f
            return drate / bestLag
        }

        private fun readSample(b: ByteArray, off: Int, encoding: Int): Float {
            return when (encoding) {
                ENC_FLOAT -> java.nio.ByteBuffer.wrap(b, off, 4)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).float
                ENC_S8 -> ((b[off].toInt() and 0xff) - 128) / 128f
                ENC_S16 -> {
                    val v = (b[off].toInt() and 0xff) or (b[off + 1].toInt() shl 8)
                    v.toShort() / 32768f
                }
                ENC_S24 -> {
                    var v = (b[off].toInt() and 0xff) or
                        ((b[off + 1].toInt() and 0xff) shl 8) or
                        (b[off + 2].toInt() shl 16)
                    if (v and 0x800000 != 0) v = v or -0x1000000
                    v / 8388608f
                }
                ENC_S32 -> {
                    val v = (b[off].toInt() and 0xff) or
                        ((b[off + 1].toInt() and 0xff) shl 8) or
                        ((b[off + 2].toInt() and 0xff) shl 16) or
                        (b[off + 3].toInt() shl 24)
                    (v.toDouble() / 2147483648.0).toFloat()
                }
                else -> 0f
            }
        }
    }
}
