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
 */
class AudioCapture(private val context: Context) {

    private val tag = AudioCapture::class.simpleName

    enum class Source { MIC, INTERNAL }

    private var record: AudioRecord? = null
    private var worker: Thread? = null

    @Volatile
    private var running = false

    companion object {
        const val SAMPLE_RATE = 48000
        private const val FRAMES = 960 // 20 ms
    }

    @SuppressLint("MissingPermission")
    fun start(source: Source, projection: MediaProjection?, onPcm: (ByteArray) -> Unit) {
        stop()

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
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                throw IllegalStateException("internal audio capture needs Android 10+")
            }
            val mediaProjection = projection
                ?: throw IllegalArgumentException("internal audio needs a MediaProjection")
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            builder.setAudioPlaybackCaptureConfig(config)
        }

        val recorder = builder.build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("AudioRecord init failed")
        }

        record = recorder
        running = true
        recorder.startRecording()
        worker = thread(name = "AudioCapture") {
            try {
                if (isMic) {
                    readMono(recorder, onPcm)
                } else {
                    readStereo(recorder, onPcm)
                }
            } catch (e: Exception) {
                Log.e(tag, e.stackTraceToString())
            }
        }
        Log.d(tag, "capture started: $source")
    }

    private fun readMono(recorder: AudioRecord, onPcm: (ByteArray) -> Unit) {
        val mono = ShortArray(FRAMES)
        while (running) {
            val read = recorder.read(mono, 0, mono.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) {
                continue
            }
            val buffer = ByteBuffer.allocate(read * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until read) {
                val sample = mono[i]
                buffer.putShort(sample)
                buffer.putShort(sample)
            }
            onPcm(buffer.array())
        }
    }

    private fun readStereo(recorder: AudioRecord, onPcm: (ByteArray) -> Unit) {
        val stereo = ShortArray(FRAMES * 2)
        while (running) {
            val read = recorder.read(stereo, 0, stereo.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) {
                continue
            }
            val buffer = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until read) {
                buffer.putShort(stereo[i])
            }
            onPcm(buffer.array())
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
        worker?.join(500)
        worker = null
    }
}
