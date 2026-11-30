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
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.ui.MainActivity

/**
 * Foreground service that streams the phone microphone or internal audio to
 * the PC while the playback session is independent.
 */
class CaptureService : Service() {

    private val tag = CaptureService::class.simpleName

    private fun log(message: String) {
        Log.d(tag, message)
    }

    private val client = CaptureClient()
    private val capture = AudioCapture(this)

    private var projection: MediaProjection? = null

    companion object {
        const val ACTION_START = "io.github.mkckr0.audio_share_app.action.START_CAPTURE"
        const val ACTION_STOP = "io.github.mkckr0.audio_share_app.action.STOP_CAPTURE"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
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
                val host = intent.getStringExtra(EXTRA_HOST) ?: return START_NOT_STICKY
                val port = intent.getIntExtra(EXTRA_PORT, 65530)
                log("start source=$source host=$host port=$port")
                startForegroundCompat(source)
                log("foreground ok")
                startStreaming(source, host, port, intent)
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

    private fun startStreaming(source: String, host: String, port: Int, intent: Intent) {
        try {
            val audioSource = if (source == SOURCE_INTERNAL) AudioCapture.Source.INTERNAL else AudioCapture.Source.MIC

            if (audioSource == AudioCapture.Source.INTERNAL) {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                } ?: throw IllegalArgumentException("missing MediaProjection result")

                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projection = manager.getMediaProjection(resultCode, data)
                projection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.d(tag, "MediaProjection stopped")
                        stopSelf()
                    }
                }, null)
            }

            log("client.start")
            client.start(host, port) { message ->
                log("client error: $message")
                stopSelf()
            }

            log("capture.start")
            capture.start(audioSource, projection) { pcm ->
                client.send(pcm)
            }
            log("capture started")
            isRunning = true
        } catch (e: Exception) {
            log(e.stackTraceToString())
            stopSelf()
        }
    }

    override fun onDestroy() {
        log("onDestroy")
        isRunning = false
        capture.stop()
        client.stop()
        projection?.stop()
        projection = null
        super.onDestroy()
    }
}
