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

package io.github.yveswost.audioring.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.os.bundleOf
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.yveswost.audioring.BuildConfig
import io.github.yveswost.audioring.R
import io.github.yveswost.audioring.model.AppSettingsKeys
import io.github.yveswost.audioring.model.Asset
import io.github.yveswost.audioring.model.Channel
import io.github.yveswost.audioring.model.NetworkConfigKeys
import io.github.yveswost.audioring.model.SendSource
import io.github.yveswost.audioring.model.appSettingsDataStore
import io.github.yveswost.audioring.model.getBoolean
import io.github.yveswost.audioring.model.getInteger
import io.github.yveswost.audioring.model.networkConfigDataStore
import io.github.yveswost.audioring.service.PlaybackService
import io.github.yveswost.audioring.service.SessionManager
import io.github.yveswost.audioring.ui.screen.MainScreen
import io.github.yveswost.audioring.ui.theme.AppTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val tag = MainActivity::class.simpleName

    private lateinit var _mediaControllerFuture: ListenableFuture<MediaController>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContent {
            AppTheme {
                MainScreen()
            }
        }

        // The "Update" channel belongs to the in-app updater. Builds without the
        // updater (F-Droid) must not leave a channel that never fires, so drop it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (BuildConfig.SELF_UPDATE) {
                val channel = NotificationChannel(
                    Channel.UPDATE.id,
                    Channel.UPDATE.title,
                    Channel.UPDATE.importance
                )
                notificationManager.createNotificationChannel(channel)
            } else {
                notificationManager.deleteNotificationChannel(Channel.UPDATE.id)
            }
        }

        // request permissions
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }

        // create MediaController
        val sessionToken =
            SessionToken(this, ComponentName(this, PlaybackService::class.java))
        _mediaControllerFuture = MediaController.Builder(this, sessionToken)
            .setConnectionHints(bundleOf("src" to "MainActivity"))
            .buildAsync()

        // auto start: restore whichever legs were left on
        MainScope().launch {
            val appSettings = appSettingsDataStore.data.first()
            val autoStart = appSettings[booleanPreferencesKey(AppSettingsKeys.START_PLAYBACK_WHEN_APP_START)] ?: getBoolean(
                R.bool.default_start_playback_when_app_start)

            if (autoStart) {
                val net = networkConfigDataStore.data.first()
                if (net[booleanPreferencesKey(NetworkConfigKeys.LISTEN_ENABLED)] == true) {
                    val port = net[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)]
                        ?: getInteger(R.integer.default_port)
                    val sendSource = appSettings[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)] ?: SendSource.OFF
                    SessionManager.startListen(
                        this@MainActivity,
                        SessionManager.Config(
                            mode = SessionManager.MODE_LISTEN,
                            host = "",
                            port = port,
                            sendEnabled = sendSource != SendSource.OFF,
                        ),
                    )
                }
                if (net[booleanPreferencesKey(NetworkConfigKeys.CONNECT_ENABLED)] == true) {
                    awaitMediaController().play()
                }
            }
        }
    }

    override fun onDestroy() {
        MediaController.releaseFuture(_mediaControllerFuture)

        super.onDestroy()
    }

    suspend fun awaitMediaController(): MediaController {
        return _mediaControllerFuture.await()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        // tap update notification to start downloading (GitHub release build only;
        // the F-Droid build has no update channel of its own)
        if (BuildConfig.SELF_UPDATE && intent.getStringExtra("action") == "update") {

            val apkAsset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("apkAsset", Asset::class.java)!!
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra("apkAsset")!!
            }

            // download via Browser
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkAsset.browserDownloadUrl)))

            /*
            // download via DownloadManager
            val downloadManager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val preferences = PreferenceManager.getDefaultSharedPreferences(application)
            var downloadId = preferences.getLong("update_download_id", -1)
            if (downloadManager.getUriForDownloadedFile(downloadId) != null) {
                val cursor =
                    downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
                val index = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
                if (cursor.moveToFirst() && cursor.getString(index) == apkAsset.name) {
                    @Suppress("NAME_SHADOWING") val intent = Intent(Intent.ACTION_VIEW)
                    intent.setDataAndType(
                        downloadManager.getUriForDownloadedFile(downloadId),
                        downloadManager.getMimeTypeForDownloadedFile(downloadId)
                    )
                    intent.setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(intent)
                }
                cursor.close()
            } else {
                downloadManager.remove(downloadId)
                preferences.edit().remove("update_download_id").apply()

                // Enqueue a new download
                val request =
                    DownloadManager.Request(Uri.parse(apkAsset.browserDownloadUrl)).apply {
                        setTitle(apkAsset.name)
                        setDestinationInExternalFilesDir(
                            this@MainActivity, null, apkAsset.name
                        )
                        setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE.or(
                                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                            )
                        )
                    }
                downloadId = downloadManager.enqueue(request)
                preferences.edit().putLong("update_download_id", downloadId).apply()
                Log.d(tag, "download ${apkAsset.name} $downloadId")
            }
            // */
        }
    }

}
