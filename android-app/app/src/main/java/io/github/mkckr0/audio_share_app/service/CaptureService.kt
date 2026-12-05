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

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.datastore.preferences.core.intPreferencesKey
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.NetworkConfigKeys
import io.github.mkckr0.audio_share_app.model.getInteger
import io.github.mkckr0.audio_share_app.model.networkConfigDataStore
import io.github.mkckr0.audio_share_app.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Foreground service that captures the microphone or internal audio and
 * feeds it into the listen leg of SessionManager. If the listen leg is not
 * running yet we start it directly so sending works even without the UI.
 */
class CaptureService : Service() {

    private val tag: String = CaptureService::class.simpleName ?: "CaptureService"

    private fun log(message: String) {
        AppLog.d(tag, message)
    }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        log("onCreate")
    }

    private val capture = AudioCapture(this)
    private val scope = MainScope()

    private var projection: MediaProjection? = null
    private var keepAliveDisplay: VirtualDisplay? = null

    companion object {
        const val ACTION_START = "io.github.mkckr0.audio_share_app.action.START_CAPTURE"
        const val ACTION_STOP = "io.github.mkckr0.audio_share_app.action.STOP_CAPTURE"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        const val SOURCE_MIC = "mic"
        const val SOURCE_INTERNAL = "internal"

        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 3

        @Volatile
        var isRunning = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Capture only; the listen leg keeps running without us.
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val source = intent.getStringExtra(EXTRA_SOURCE) ?: SOURCE_MIC
                log("start source=$source")
                // Android 14+ requires the foreground service (type mediaProjection)
                // to be promoted BEFORE getMediaProjection(); the reverse order makes
                // getMediaProjection throw and leaves the service never promoted.
                startForegroundCompat(source)
                log("foreground ok")

                if (source == SOURCE_INTERNAL) {
                    try {
                        createProjection(intent)
                        log("projection ok")
                    } catch (e: Exception) {
                        AppLog.e(tag, "create projection failed", e)
                        Log.wtf(tag, "create projection failed", e)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                }
                startStreaming(source)
                // Never let the system recreate a capture without a MediaProjection
                // token: a restarted instance could only sit there with a silent
                // notification and no audio.
                return START_NOT_STICKY
            }
        }
        // Null intent means the system rebuilt the service after a kill. There is
        // nothing to resume, so tear down instead of idling in the background.
        log("unexpected start intent=${intent?.action}")
        shutdown()
        return START_NOT_STICKY
    }

    /** Removing the task means the user is done: stop the session and ourselves. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        log("onTaskRemoved")
        shutdown()
        super.onTaskRemoved(rootIntent)
    }

    /** Full stop: session legs, capture, projection, notification and service. */
    private fun shutdown() {
        log("shutdown")
        isRunning = false
        SessionManager.stop()
        capture.stop()
        keepAliveDisplay?.release()
        keepAliveDisplay = null
        projection?.stop()
        projection = null
        SoundMeter.capture.reset()
        stopForegroundAndNotification()
        stopSelf()
    }

    private fun stopForegroundAndNotification() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
    }

    private fun startForegroundCompat(source: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.label_capture_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val intent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.label_capture_title))
            .setContentText(getString(R.string.label_capture_text))
            .setContentIntent(intent)
            .setOngoing(true)
            .build()

        val type = if (source == SOURCE_INTERNAL && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun createProjection(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        } ?: throw IllegalArgumentException("missing MediaProjection result")

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("getMediaProjection returned null")
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                AppLog.d(tag, "MediaProjection stopped")
                stopSelf()
            }
        }, null)

        // Android 14+ tears down a projection session that never creates a
        // virtual display, which silently killed our audio-only capture. Keep
        // a 1x1 display alive for the lifetime of the session.
        try {
            keepAliveDisplay = projection?.createVirtualDisplay(
                "audio-ring",
                1,
                1,
                160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                null,
                null,
                null
            )
            log("keepalive display created=${keepAliveDisplay != null}")
        } catch (e: Exception) {
            Log.e(tag, "keepalive display failed", e)
            Log.wtf(tag, "keepalive display failed", e)
        }
    }

    private fun startStreaming(source: String) {
        try {
            val audioSource = if (source == SOURCE_INTERNAL) AudioCapture.Source.INTERNAL else AudioCapture.Source.MIC

            log("capture.start")
            SoundMeter.capture.reset()
            capture.start(audioSource, projection) { pcm ->
                // Visualizer tap: capture is always stereo PCM16 48 kHz.
                SoundMeter.capture.feed(pcm, pcm.size, SoundMeter.ENC_S16, 2, AudioCapture.SAMPLE_RATE)
                SessionManager.sendPcm(pcm)
            }
            log("capture started")
            isRunning = true
            SessionManager.setCaptureActive(true)

            // Make sure the listen leg exists; capture only feeds the listen
            // leg, so start it directly instead of going through the media
            // session (which drives the receive leg).
            if (!SessionManager.listenRunning) {
                scope.launch {
                    try {
                        val prefs = networkConfigDataStore.data.first()
                        val port = prefs[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)]
                            ?: getInteger(R.integer.default_port)
                        SessionManager.startListen(
                            this@CaptureService,
                            SessionManager.Config(
                                mode = SessionManager.MODE_LISTEN,
                                host = "",
                                port = port,
                                sendEnabled = true,
                            ),
                        )
                    } catch (e: Exception) {
                        log("start listen failed: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            AppLog.e(tag, "capture start failed", e)
            Log.wtf(tag, "capture start failed", e)
            stopSelf()
        }
    }

    override fun onDestroy() {
        log("onDestroy")
        isRunning = false
        SessionManager.setCaptureActive(false)
        capture.stop()
        keepAliveDisplay?.release()
        keepAliveDisplay = null
        projection?.stop()
        projection = null
        // Covers every stop path (action, error, shutdown) so the ongoing
        // notification never outlives the service.
        stopForegroundAndNotification()
        super.onDestroy()
    }
}