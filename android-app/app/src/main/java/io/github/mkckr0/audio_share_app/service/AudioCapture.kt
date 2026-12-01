/*
 *    Copyright 2022-2024 mkckr0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package io.github.mkckr0.audio_share_app.service

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Captures the phone microphone or the phone's internal playback
 * (MediaProjection + AudioPlaybackCapture) as stereo PCM 16 bit, 48 kHz.
 *
 * The native AudioRecord track can be invalidated by the audio policy at any
 * time (a player starting / stopping, an audio focus change, a device route
 * change). On some Android 11 devices the native auto-restore then fails
 * permanently, so a blocking read spins forever on a dead track. We therefore
 * read non-blocking, detect the error ourselves, and rebuild a fresh
 * AudioRecord (reusing the still-valid MediaProjection for internal audio)
 * with a short backoff instead of relying on the native restore.
 */
class AudioCapture(private val context: Context) {

    private val tag: String = AudioCapture::class.simpleName ?: "AudioCapture"

    enum class Source { MIC, INTERNAL }

    private var record: AudioRecord? = null
    private var worker: Thread? = null

    @Volatile
    private var running = false

    private var source: Source = Source.MIC
    private var projection: MediaProjection? = null
    private var onPcm: ((ByteArray) -> Unit)? = null

    companion object {
        const val SAMPLE_RATE = 48000
        private const val FRAMES = 960 // 20 ms
        private const val REBUILD_BACKOFF_MS = 250L
        private const val MAX_CONSECUTIVE_BUILD_FAILURES = 20
    }

    @SuppressLint("MissingPermission")
    fun start(source: Source, projection: MediaProjection?, onPcm: (ByteArray) -> Unit) {
        stop()
        AppLog.init(context)

        this.source = source
        this.projection = projection
        this.onPcm = onPcm

        if (source == Source.INTERNAL) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                throw IllegalStateException("internal audio capture needs Android 10+")
            }
            if (projection == null) {
                throw IllegalArgumentException("internal audio needs a MediaProjection")
            }
        }

        // Fail fast if the very first build cannot initialise.
        val first = buildRecord()
        first.release()

        running = true
        worker = thread(name = "AudioCapture") {
            var buildFailures = 0
            while (running) {
                val recorder = try {
                    buildRecord()
                } catch (e: Exception) {
                    AppLog.e(tag, "build failed: ${e.message}", e)
                    null
                }
                if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder?.release()
                    buildFailures++
                    if (buildFailures >= MAX_CONSECUTIVE_BUILD_FAILURES) {
                        AppLog.e(tag, "giving up after $buildFailures build failures")
                        running = false
                        break
                    }
                    sleepQuietly(REBUILD_BACKOFF_MS)
                    continue
                }
                buildFailures = 0
                record = recorder
                try {
                    recorder.startRecording()
                    val ok = if (source == Source.MIC) {
                        readMono(recorder)
                    } else {
                        readStereo(recorder)
                    }
                    if (!ok) {
                        AppLog.w(tag, "read error, rebuilding AudioRecord")
                    }
                } catch (e: Exception) {
                    AppLog.e(tag, "capture loop: ${e.message}", e)
                } finally {
                    try {
                        recorder.stop()
                    } catch (_: Exception) {
                    }
                    recorder.release()
                    if (record === recorder) {
                        record = null
                    }
                }
                if (running) {
                    sleepQuietly(REBUILD_BACKOFF_MS)
                }
            }
            AppLog.d(tag, "capture worker exit")
        }
        AppLog.d(tag, "capture started: $source, keep=${projection != null}")
    }

    private fun buildRecord(): AudioRecord {
        val isMic = source == Source.MIC
        val channelMask = if (isMic) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(channelMask)
            .build()

        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT
        )
        val builder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE * 4 / 5))

        if (isMic) {
            builder.setAudioSource(MediaRecorder.AudioSource.MIC)
        } else {
            val mediaProjection = projection
                ?: throw IllegalArgumentException("internal audio needs a MediaProjection")
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            builder.setAudioPlaybackCaptureConfig(config)
        }
        return builder.build()
    }

    /** Returns false when the track died and must be rebuilt. */
    private fun readMono(recorder: AudioRecord): Boolean {
        val mono = ShortArray(FRAMES)
        val out = onPcm ?: return false
        while (running) {
            val read = recorder.read(mono, 0, mono.size, AudioRecord.READ_NON_BLOCKING)
            if (read > 0) {
                val buffer = ByteBuffer.allocate(read * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until read) {
                    val sample = mono[i]
                    buffer.putShort(sample)
                    buffer.putShort(sample)
                }
                out(buffer.array())
            } else if (read == 0) {
                sleepQuietly(2)
            } else {
                return false
            }
        }
        return true
    }

    /** Returns false when the track died and must be rebuilt. */
    private fun readStereo(recorder: AudioRecord): Boolean {
        val stereo = ShortArray(FRAMES * 2)
        val out = onPcm ?: return false
        while (running) {
            val read = recorder.read(stereo, 0, stereo.size, AudioRecord.READ_NON_BLOCKING)
            if (read > 0) {
                val buffer = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until read) {
                    buffer.putShort(stereo[i])
                }
                out(buffer.array())
            } else if (read == 0) {
                sleepQuietly(2)
            } else {
                return false
            }
        }
        return true
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    fun stop() {
        running = false
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        record?.release()
        record = null
        worker?.join(1000)
        worker = null
        onPcm = null
    }
}