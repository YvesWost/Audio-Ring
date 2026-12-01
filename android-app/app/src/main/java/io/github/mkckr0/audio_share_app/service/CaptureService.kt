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
import android.content.ComponentName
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
import androidx.core.os.bundleOf
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/**
 * Foreground service that captures the microphone or internal audio and
 * feeds it into the shared peer session (SessionManager). The session itself
 * is owned by PlaybackService; if it is not running yet we start it through
 * the media controller so sending works even without the UI.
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
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val source = intent.getStringExtra(EXTRA_SOURCE) ?: SOURCE_MIC
                log(
                    "start source=$source rc=" +
                        intent.getIntExtra(EXTRA_RESULT_CODE, -1) +
                        " data=" + (intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA) != null)
                )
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
                return START_STICKY
            }
        }
        return START_NOT_STICKY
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
                Log.d(tag, "MediaProjection stopped")
                stopSelf()
            }
        }, null)

        // Android 14+ tears down a projection session that never creates a
        // virtual display, which silently killed our audio-only capture. Keep
        // a 1x1 display alive for the lifetime of the session.
        try {
            keepAliveDisplay = projection?.createVirtualDisplay(
                "audio-share",
                2,
                2,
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
            var chunks = 0
            var sentBytes = 0L
            capture.start(audioSource, projection) { pcm ->
                chunks++
                if (chunks == 1 || chunks % 50 == 0) {
                    log("pcm chunk=$chunks bytes=${pcm.size} total=$sentBytes session=$SessionManager.isRunning")
                }
                sentBytes += pcm.size
                SessionManager.sendPcm(pcm)
            }
            log("capture started")
            isRunning = true
            SessionManager.setCaptureActive(true)

            // Make sure the peer session exists; PlaybackService owns it.
            if (!SessionManager.isRunning) {
                scope.launch {
                    try {
                        val sessionToken = SessionToken(
                            this@CaptureService,
                            ComponentName(this@CaptureService, PlaybackService::class.java)
                        )
                        val controller = MediaController.Builder(this@CaptureService, sessionToken)
                            .setConnectionHints(bundleOf("src" to "CaptureService"))
                            .buildAsync().await()
                        controller.play()
                        controller.release()
                    } catch (e: Exception) {
                        log("start session failed: ${e.message}")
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
        super.onDestroy()
    }
}