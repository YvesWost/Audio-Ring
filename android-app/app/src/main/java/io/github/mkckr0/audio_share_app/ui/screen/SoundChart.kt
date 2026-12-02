/*
 *    Audio Ring - scrolling "sound string" chart.
 *
 *    The curve moves left as time passes and new samples appear on the
 *    right. Height encodes loudness (dB, adaptive range so the signal fills
 *    the chart), line colour encodes pitch (hue blue = low to red = high,
 *    adaptive so the observed pitch span covers the whole colour range).
 *    The x axis is time (~10 s window).
 */

package io.github.mkckr0.audio_share_app.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import io.github.mkckr0.audio_share_app.service.SoundMeter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.max
import kotlin.math.min

private const val CAPACITY = 300
private const val POINTS_PER_SEC = 30
private val CHART_BG = Color(0xFF101418)
private val CHART_GRID = Color(0xFF262E36)
private val CHART_UNVOICED = Color(0xFF808A94)
private val CHART_TEXT = Color(0xFFAAB4BE)

@Composable
fun SoundChart(
    channel: SoundMeter.Channel,
    modifier: Modifier = Modifier,
) {
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(channel) {
        while (isActive) {
            delay(33)
            tick++
        }
    }

    val points = remember(tick) { channel.snapshot(CAPACITY) }

    Box(modifier = modifier.fillMaxWidth().height(96.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(CHART_BG)
            val w = size.width
            val h = size.height
            if (w <= 4f || h <= 4f) return@Canvas

            val step = (w - 1f) / (CAPACITY - 1)
            // One vertical grid line per second.
            for (s in 1 until CAPACITY / POINTS_PER_SEC) {
                val x = w - 1f - s * POINTS_PER_SEC * step
                drawLine(CHART_GRID, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
            }

            if (points.size < 2) {
                drawLine(CHART_GRID, Offset(0f, h - 2f), Offset(w, h - 2f), strokeWidth = 1f)
                return@Canvas
            }

            // Adaptive loudness range: the observed signal fills the height.
            var lo = 0f
            var hi = -100f
            var pitchLo = Float.MAX_VALUE
            var pitchHi = 0f
            for (p in points) {
                lo = min(lo, p.db)
                hi = max(hi, p.db)
                if (p.pitch > 0f) {
                    pitchLo = min(pitchLo, p.pitch)
                    pitchHi = max(pitchHi, p.pitch)
                }
            }
            lo = min(lo, hi - 12f) - 2f
            hi += 2f
            val dbSpan = hi - lo

            val hasPitch = pitchHi > 0f
            if (hasPitch && pitchHi - pitchLo < 1f) {
                pitchLo -= 30f
                pitchHi += 30f
            }
            val pitchSpan = max(1f, pitchHi - pitchLo)

            fun yOf(db: Float): Float {
                val t = ((db - lo) / dbSpan).coerceIn(0f, 1f)
                return (h - 3f) - t * (h - 6f) + 1f
            }

            fun colorOf(pitch: Float): Color {
                if (pitch <= 0f || !hasPitch) return CHART_UNVOICED
                val t = ((pitch - pitchLo) / pitchSpan).coerceIn(0f, 1f)
                // Hue 240 (blue, low) -> 0 (red, high), full saturation.
                return Color.hsv(240f * (1f - t), 0.9f, 1f)
            }

            val n = points.size
            val x0 = w - 1f - (n - 1) * step
            for (i in 1 until n) {
                drawLine(
                    color = colorOf(points[i].pitch),
                    start = Offset(x0 + (i - 1) * step, yOf(points[i - 1].db)),
                    end = Offset(x0 + i * step, yOf(points[i].db)),
                    strokeWidth = 2.5f,
                    cap = StrokeCap.Round,
                )
            }
        }

        if (points.isNotEmpty()) {
            val last = points.last()
            val text = if (last.pitch > 0f) {
                "%.0f dB  %.0f Hz".format(last.db, last.pitch)
            } else {
                "%.0f dB".format(last.db)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = CHART_TEXT,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp, top = 1.dp),
            )
        }
    }
}
