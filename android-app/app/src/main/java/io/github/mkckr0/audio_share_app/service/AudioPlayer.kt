/*
 *    Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>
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

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Player.Commands
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures.immediateVoidFuture
import com.google.common.util.concurrent.ListenableFuture
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.AppSettingsKeys
import io.github.mkckr0.audio_share_app.model.AudioConfigKeys
import io.github.mkckr0.audio_share_app.model.NetworkConfigKeys
import io.github.mkckr0.audio_share_app.model.SendSource
import io.github.mkckr0.audio_share_app.model.appSettingsDataStore
import io.github.mkckr0.audio_share_app.model.audioConfigDataStore
import io.github.mkckr0.audio_share_app.model.getFloat
import io.github.mkckr0.audio_share_app.model.getInteger
import io.github.mkckr0.audio_share_app.model.getResourceUri
import io.github.mkckr0.audio_share_app.model.networkConfigDataStore
import io.github.mkckr0.audio_share_app.pb.Client
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
class AudioPlayer(val context: Context) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val tag = AudioPlayer::class.simpleName

    private var _initState: State = State.Builder()
        .setAvailableCommands(
            Commands.Builder()
                .addAll(
                    COMMAND_PLAY_PAUSE,
                    COMMAND_STOP,
                    COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_METADATA,
                    COMMAND_RELEASE,
                )
                .build()
        )
        .build()
    private var _state: State = _initState
    override fun getState(): State = _state

    private var _audioTrack: AudioTrack? = null
    private val audioTrack get() = _audioTrack!!

    private var _loudnessEnhancer: LoudnessEnhancer? = null
    private var configJob: Job? = null
    private val loudnessEnhancer get() = _loudnessEnhancer!!

    private val scope: CoroutineScope = MainScope()

    companion object {
        var message by mutableStateOf("")
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        return future {
            Log.d(tag, "handleSetPlayWhenReady playWhenReady=$playWhenReady")
            _state = state.buildUpon().setPlayerError(null).build()
            if (playWhenReady) {
                val networkConfig = context.networkConfigDataStore.data.first()
                val mode = networkConfig[stringPreferencesKey(NetworkConfigKeys.MODE)]
                    ?: SessionManager.MODE_CONNECT
                val host = networkConfig[stringPreferencesKey(NetworkConfigKeys.HOST)]
                    ?: context.getString(R.string.default_host)
                // Each role keeps its own port preference: the connect tab
                // stores the peer port, the listen tab the local one.
                val portKey = if (mode == SessionManager.MODE_LISTEN) {
                    NetworkConfigKeys.LISTEN_PORT
                } else {
                    NetworkConfigKeys.PORT
                }
                val port = networkConfig[intPreferencesKey(portKey)]
                    ?: context.getInteger(R.integer.default_port)
                val sendSource = context.appSettingsDataStore.data.first()[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)]
                    ?: SendSource.OFF
                // The receiver never captures: close a leftover capture
                // service from a previous listen session.
                if (mode == SessionManager.MODE_CONNECT && CaptureService.isRunning) {
                    context.startService(Intent(context, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_STOP
                    })
                }

                val endpoint = if (mode == SessionManager.MODE_LISTEN) ":$port" else "$host:$port"
                val mediaItem = MediaItem.fromUri("tcp://$endpoint").buildUpon()
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Audio Share")
                            .setArtist(endpoint)
                            .setArtworkUri(context.getResourceUri(R.drawable.artwork))
                            .build()
                    )
                    .build()

                _state = state.buildUpon()
                    .setPlaylist(
                        listOf(
                            MediaItemData.Builder("media-1")
                                .setMediaItem(mediaItem)
                                .build()
                        )
                    )
                    .setCurrentMediaItemIndex(0)
                    .setPlaybackState(Player.STATE_BUFFERING)
                    .setPlayWhenReady(true, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    .build()

                SessionManager.start(
                    context = context,
                    config = SessionManager.Config(
                        mode = mode,
                        host = host,
                        port = port,
                        // Exclusive roles: only the listener captures; the
                        // receiver plays and keeps its microphone closed.
                        sendEnabled = mode == SessionManager.MODE_LISTEN && sendSource != SendSource.OFF,
                    ),
                    callback = SessionCallback(),
                )
            } else {
                _state = state.buildUpon()
                    .setPlayWhenReady(false, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    .build()
                SessionManager.stop()
                releaseTrack()
                message = context.getString(R.string.label_paused)
            }
        }
    }

    override fun handleStop(): ListenableFuture<*> {
        Log.d(tag, "handleStop")
        _state = _initState.buildUpon()
            .setPlaybackState(STATE_IDLE)
            .setPlayWhenReady(false, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()
        SessionManager.stop()
        releaseTrack()
        message = context.getString(R.string.label_stopped)
        return immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        Log.d(tag, "handleRelease")
        scope.cancel()
        SessionManager.stop()
        releaseTrack()
        _state = State.Builder().build()
        return immediateVoidFuture()
    }

    private fun releaseTrack() {
        configJob?.cancel()
        configJob = null
        _loudnessEnhancer?.run { release() }
        _loudnessEnhancer = null
        _audioTrack?.run {
            pause()
            flush()
            release()
        }
        _audioTrack = null
        synchronized(pcmLock) {
            prebuffer.reset()
            prebuffering = true
            prebufferLimit = 0
            writeErrorLogged = false
        }
    }

    private val pcmLock = Any()
    private val prebuffer = java.io.ByteArrayOutputStream()
    private var prebuffering = true
    private var prebufferLimit = 0
    private var writeErrorLogged = false

    inner class SessionCallback : SessionManager.Callback {
        private val tag = SessionCallback::class.simpleName

        override suspend fun onStatus(message: String) {
            AudioPlayer.message = message
        }

        override suspend fun onPlaybackFormat(format: Client.AudioFormat) {
            releaseTrack()

            val encoding = when (format.encoding) {
                Client.AudioFormat.Encoding.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
                Client.AudioFormat.Encoding.ENCODING_PCM_8BIT -> AudioFormat.ENCODING_PCM_8BIT
                Client.AudioFormat.Encoding.ENCODING_PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
                Client.AudioFormat.Encoding.ENCODING_PCM_24BIT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AudioFormat.ENCODING_PCM_24BIT_PACKED
                } else {
                    AudioFormat.ENCODING_INVALID
                }

                Client.AudioFormat.Encoding.ENCODING_PCM_32BIT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AudioFormat.ENCODING_PCM_32BIT
                } else {
                    AudioFormat.ENCODING_INVALID
                }

                else -> AudioFormat.ENCODING_INVALID
            }

            val channelMask = when (format.channels) {
                1 -> AudioFormat.CHANNEL_OUT_MONO
                2 -> AudioFormat.CHANNEL_OUT_STEREO
                3 -> AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER
                4 -> AudioFormat.CHANNEL_OUT_QUAD
                5 -> AudioFormat.CHANNEL_OUT_QUAD or AudioFormat.CHANNEL_OUT_FRONT_CENTER
                6 -> AudioFormat.CHANNEL_OUT_5POINT1
                7 -> AudioFormat.CHANNEL_OUT_5POINT1 or AudioFormat.CHANNEL_OUT_BACK_CENTER
                8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
                else -> AudioFormat.CHANNEL_INVALID
            }

            Log.i(tag, "encoding: $encoding, channelMask: $channelMask, sampleRate: ${format.sampleRate}")

            val minBufferSize = AudioTrack.getMinBufferSize(format.sampleRate, channelMask, encoding)
            Log.i(tag, "min buffer size: $minBufferSize bytes")

            val audioConfig = context.audioConfigDataStore.data.first()

            val bufferScale =
                (audioConfig[floatPreferencesKey(AudioConfigKeys.BUFFER_SCALE)] ?: context.getFloat(
                    R.string.default_buffer_scale
                )).toInt()
            Log.i(tag, "buffer scale: $bufferScale")

            _audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(encoding)
                        .setChannelMask(channelMask)
                        .setSampleRate(format.sampleRate)
                        .build()
                )
                .setBufferSizeInBytes(minBufferSize * bufferScale)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val volume = audioConfig[floatPreferencesKey(AudioConfigKeys.VOLUME)]
                ?: context.getFloat(R.string.default_volume)
            Log.i(tag, "volume: $volume")
            audioTrack.setVolume(volume)

            val loudnessEnhancerGain =
                (audioConfig[floatPreferencesKey(AudioConfigKeys.LOUDNESS_ENHANCER)]
                    ?: context.getFloat(R.string.default_loudness_enhancer)).toInt()
            Log.i(tag, "loudness enhancer: ${loudnessEnhancerGain}mB")
            if (loudnessEnhancerGain > 0) {
                _loudnessEnhancer = LoudnessEnhancer(audioTrack.audioSessionId)
                loudnessEnhancer.setTargetGain(loudnessEnhancerGain)
                loudnessEnhancer.setEnabled(true)
            }

            audioTrack.play()
            observeAudioConfig()
        }

        private fun observeAudioConfig() {
            configJob?.cancel()
            configJob = scope.launch {
                context.audioConfigDataStore.data.collect { prefs ->
                    val track = _audioTrack ?: return@collect

                    val volume = prefs[floatPreferencesKey(AudioConfigKeys.VOLUME)]
                        ?: context.getFloat(R.string.default_volume)
                    track.setVolume(volume)

                    val gain = (prefs[floatPreferencesKey(AudioConfigKeys.LOUDNESS_ENHANCER)]
                        ?: context.getFloat(R.string.default_loudness_enhancer)).toInt()
                    if (gain <= 0) {
                        _loudnessEnhancer?.setEnabled(false)
                        return@collect
                    }
                    val enhancer = _loudnessEnhancer
                        ?: LoudnessEnhancer(track.audioSessionId).also { _loudnessEnhancer = it }
                    enhancer.setTargetGain(gain)
                    enhancer.setEnabled(true)
                }
            }
        }

        override suspend fun onPlaybackStarted() {
            _state = state.buildUpon()
                .setPlaybackState(STATE_READY)
                .build()
            invalidateState()
            Log.d(tag, "onPlaybackStarted")
            message = context.getString(R.string.label_started)
        }

        override suspend fun onPlaybackStopped() {
            releaseTrack()
            _state = state.buildUpon()
                .setPlaybackState(Player.STATE_BUFFERING)
                .build()
            invalidateState()
        }

        private fun writePcm(bytes: ByteArray, size: Int) {
            val track = _audioTrack ?: return
            val written = track.write(bytes, 0, size, AudioTrack.WRITE_NON_BLOCKING)
            if (written < 0 && !writeErrorLogged) {
                writeErrorLogged = true
                Log.e(tag, "AudioTrack.write failed: $written")
            }
        }

        override suspend fun onAudioData(audioData: ByteBuffer) {
            val track = _audioTrack ?: return
            val bytes = ByteArray(audioData.remaining())
            audioData.get(bytes)

            synchronized(pcmLock) {
                if (prebuffering) {
                    if (prebufferLimit == 0) {
                        // 60 ms of audio absorbs the jitter of tunnels and Wi-Fi
                        prebufferLimit = maxOf(4096, track.sampleRate * track.channelCount * 2 * 60 / 1000)
                    }
                    prebuffer.write(bytes)
                    if (prebuffer.size() < prebufferLimit) {
                        return
                    }
                    val pending = prebuffer.toByteArray()
                    prebuffer.reset()
                    prebuffering = false
                    writePcm(pending, pending.size)
                    return
                }
                writePcm(bytes, bytes.size)
            }
        }
    }

    /**
     * All exceptions in ListenableFuture will be suppressed, need log it
     */
    private fun future(block: suspend CoroutineScope.() -> Unit): ListenableFuture<*> {
        return scope.future {
            try {
                block()
            } catch (e: Exception) {
                Log.e(tag, e.stackTraceToString())
            }
        }
    }
}