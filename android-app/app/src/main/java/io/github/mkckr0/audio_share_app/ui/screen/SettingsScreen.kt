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

package io.github.mkckr0.audio_share_app.ui.screen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.mkckr0.audio_share_app.BuildConfig
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.AppSettingsKeys
import io.github.mkckr0.audio_share_app.model.NetworkConfigKeys
import io.github.mkckr0.audio_share_app.model.SendSource
import io.github.mkckr0.audio_share_app.model.WorkName
import io.github.mkckr0.audio_share_app.model.appSettingsDataStore
import io.github.mkckr0.audio_share_app.model.networkConfigDataStore
import io.github.mkckr0.audio_share_app.model.getBoolean
import io.github.mkckr0.audio_share_app.model.getInteger
import io.github.mkckr0.audio_share_app.ui.base.EditTextPreference
import io.github.mkckr0.audio_share_app.ui.base.Preference
import io.github.mkckr0.audio_share_app.ui.base.PreferenceCategory
import io.github.mkckr0.audio_share_app.ui.base.PreferenceScreen
import io.github.mkckr0.audio_share_app.ui.base.SwitchPreference
import io.github.mkckr0.audio_share_app.ui.base.rememberIntent
import io.github.mkckr0.audio_share_app.ui.theme.AppTheme
import io.github.mkckr0.audio_share_app.ui.theme.isDynamicColorFromWallpaperAvailable
import io.github.mkckr0.audio_share_app.service.CaptureService
import io.github.mkckr0.audio_share_app.ui.theme.parseColor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.github.mkckr0.audio_share_app.worker.UpdateWorker
import java.util.concurrent.TimeUnit

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen() {

    val tag = "SettingsScreen"

    val context = LocalContext.current

    PreferenceScreen {

        PreferenceCategory(context.getString(R.string.label_auto_start)) {
            SwitchPreference(
                icon = Icons.Default.PowerSettingsNew,
                key = AppSettingsKeys.START_PLAYBACK_WHEN_SYSTEM_BOOT,
                title = context.getString(R.string.label_auto_start_when_system_boots),
                defaultValue = context.getBoolean(R.bool.default_start_playback_when_system_boot)
            )
            SwitchPreference(
                icon = Icons.Default.PlayCircle,
                key = AppSettingsKeys.START_PLAYBACK_WHEN_APP_START,
                title = context.getString(R.string.label_auto_start_when_app_starts),
                defaultValue = context.getBoolean(R.bool.default_start_playback_when_app_start)
            )
        }

        PreferenceCategory(context.getString(R.string.label_send_to_pc)) {
            val scope = rememberCoroutineScope()
            var sendSource by remember { mutableStateOf(SendSource.OFF) }
            var showSendDialog by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                sendSource = context.appSettingsDataStore.data.first()[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)]
                    ?: SendSource.OFF
            }

            val startCapture = { source: String, data: Intent?, resultCode: Int ->
                scope.launch {
                    val network = context.networkConfigDataStore.data.first()
                    val host = network[stringPreferencesKey(NetworkConfigKeys.HOST)]
                        ?: context.getString(R.string.default_host)
                    val port = network[intPreferencesKey(NetworkConfigKeys.PORT)]
                        ?: context.getInteger(R.integer.default_port)
                    val intent = Intent(context, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_START
                        putExtra(CaptureService.EXTRA_SOURCE, source)
                        putExtra(CaptureService.EXTRA_HOST, host)
                        putExtra(CaptureService.EXTRA_PORT, port)
                        if (data != null) {
                            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                            putExtra(CaptureService.EXTRA_RESULT_DATA, data)
                        }
                    }
                    ContextCompat.startForegroundService(context, intent)
                    context.appSettingsDataStore.edit { preferences ->
                        preferences[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)] = source
                    }
                    sendSource = source
                }
            }

            val stopCapture = {
                context.startService(Intent(context, CaptureService::class.java).apply {
                    action = CaptureService.ACTION_STOP
                })
                scope.launch {
                    context.appSettingsDataStore.edit { preferences ->
                        preferences[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)] = SendSource.OFF
                    }
                    sendSource = SendSource.OFF
                }
            }

            val micPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    startCapture(CaptureService.SOURCE_MIC, null, 0)
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.label_mic_permission_denied),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            val projectionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                val data = result.data
                if (result.resultCode == Activity.RESULT_OK && data != null) {
                    startCapture(CaptureService.SOURCE_INTERNAL, data, result.resultCode)
                }
            }

            val chooseSource = { value: String ->
                showSendDialog = false
                when (value) {
                    SendSource.MIC -> {
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            startCapture(CaptureService.SOURCE_MIC, null, 0)
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }

                    SendSource.INTERNAL -> {
                        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        projectionLauncher.launch(manager.createScreenCaptureIntent())
                    }

                    else -> stopCapture()
                }
            }

            Preference(
                icon = Icons.Default.Mic,
                title = context.getString(R.string.label_send_source),
                summary = when (sendSource) {
                    SendSource.MIC -> context.getString(R.string.label_send_source_mic)
                    SendSource.INTERNAL -> context.getString(R.string.label_send_source_internal)
                    else -> context.getString(R.string.label_send_source_off)
                },
                onClick = { showSendDialog = true }
            )

            if (showSendDialog) {
                AlertDialog(
                    onDismissRequest = { showSendDialog = false },
                    title = { Text(context.getString(R.string.label_send_source)) },
                    text = {
                        Column {
                            listOf(
                                SendSource.OFF to context.getString(R.string.label_send_source_off),
                                SendSource.MIC to context.getString(R.string.label_send_source_mic),
                                SendSource.INTERNAL to context.getString(R.string.label_send_source_internal)
                            ).forEach { item ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { chooseSource(item.first) }
                                ) {
                                    RadioButton(
                                        selected = sendSource == item.first,
                                        onClick = { chooseSource(item.first) }
                                    )
                                    Text(item.second)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showSendDialog = false }) {
                            Text(context.getString(android.R.string.ok))
                        }
                    }
                )
            }
        }


        val getBatteryOptimizationState = {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (powerManager.isIgnoringBatteryOptimizations(BuildConfig.APPLICATION_ID)) {
                context.getString(R.string.label_ignored)
            } else {
                context.getString(R.string.label_not_ignored)
            }
        }
        var batteryOptimizationState by remember {
            mutableStateOf(getBatteryOptimizationState())
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            batteryOptimizationState = getBatteryOptimizationState()
        }

        PreferenceCategory(context.getString(R.string.label_battery_optimization)) {
            Preference(
                icon = Icons.Default.BatterySaver,
                title = context.getString(R.string.label_request_battery_optimization),
                summary = batteryOptimizationState,
                intent = rememberIntent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "package:${BuildConfig.APPLICATION_ID}"
                )
            )
            Preference(
                icon = Icons.Default.Settings,
                title = context.getString(R.string.label_battery_optimization_settings),
                intent = rememberIntent(
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                )
            )
        }

        PreferenceCategory(context.getString(R.string.label_appearance)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Preference(
                    icon = Icons.Default.Translate,
                    title = context.getString(R.string.label_language),
                    intent = rememberIntent(
                        Settings.ACTION_APP_LOCALE_SETTINGS,
                        "package:${BuildConfig.APPLICATION_ID}"
                    )
                )
            }
            if (isDynamicColorFromWallpaperAvailable()) {
                SwitchPreference(
                    icon = Icons.Default.Wallpaper,
                    key = AppSettingsKeys.DYNAMIC_COLOR_FROM_WALLPAPER,
                    title = context.getString(R.string.label_dynamic_color_from_wallpaper),
                    defaultValue = context.getBoolean(R.bool.default_dynamic_color_from_wallpaper),
                )
            }
            EditTextPreference(
                icon = Icons.Default.ColorLens,
                key = AppSettingsKeys.DYNAMIC_COLOR_FROM_SEED_COLOR,
                title = context.getString(R.string.label_dynamic_color_from_seed_color),
                defaultValue = context.getString(R.string.default_dynamic_color_from_seed_color),
            ) { newValue ->
                if (newValue.isBlank()) {
                    Toast.makeText(context, context.getString(R.string.label_color_is_invalid), Toast.LENGTH_SHORT).show()
                    return@EditTextPreference false
                }
                try {
                    Color.parseColor(newValue)
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, context.getString(R.string.label_color_is_invalid), Toast.LENGTH_SHORT).show()
                    return@EditTextPreference false
                }
                return@EditTextPreference true
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PreferenceCategory(context.getString(R.string.label_notification)) {
                Preference(
                    icon = Icons.Default.Notifications,
                    title = context.getString(R.string.label_notification_settings),
                    intent = rememberIntent(
                        Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                        extras = Bundle().apply {
                            putString(Settings.EXTRA_APP_PACKAGE, BuildConfig.APPLICATION_ID)
                        }
                    )
                )
            }
        }

        PreferenceCategory(context.getString(R.string.label_update)) {
            val workManager = remember { WorkManager.getInstance(context.applicationContext) }
            SwitchPreference(
                icon = Icons.Default.Autorenew,
                key = AppSettingsKeys.AUTO_CHECK_FOR_UPDATE,
                title = context.getString(R.string.label_auto_check_for_update),
                defaultValue = context.getBoolean(R.bool.default_auto_check_for_update),
            ) { checked ->
                if (checked) {
                    Log.d(tag, "UpdateWorker beginAutoUpdate")
                    val updateWorker =
                        PeriodicWorkRequestBuilder<UpdateWorker>(
                            3, TimeUnit.HOURS,
                            5, TimeUnit.MINUTES,
//                            PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS, TimeUnit.MILLISECONDS,
//                            PeriodicWorkRequest.MIN_PERIODIC_FLEX_MILLIS, TimeUnit.MILLISECONDS,
                        ).build()
                    workManager.enqueueUniquePeriodicWork(
                        WorkName.AUTO_CHECK_UPDATE.value,
                        ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                        updateWorker
                    )
                } else {
                    Log.d(tag, "UpdateWorker stopAutoUpdate")
                    workManager.cancelUniqueWork(WorkName.AUTO_CHECK_UPDATE.value)
                }
            }
            Preference(
                icon = Icons.Default.Update,
                title = context.getString(R.string.label_check_for_update),
            ) {
                val work = OneTimeWorkRequestBuilder<UpdateWorker>().build()
                workManager.enqueueUniqueWork(
                    WorkName.CHECK_UPDATE.value,
                    ExistingWorkPolicy.REPLACE,
                    work
                )
            }
            Preference(
                icon = Icons.Default.NewReleases,
                title = context.getString(R.string.label_latest_release),
                intent = rememberIntent(
                    Intent.ACTION_VIEW,
                    stringResource(R.string.latest_release_url)
                )
            )
        }

        PreferenceCategory(context.getString(R.string.label_about)) {
            Preference(
                icon = R.drawable.github_mark,
                title = "Audio Share",
                summary = stringResource(R.string.project_url),
                intent = rememberIntent(
                    Intent.ACTION_VIEW,
                    stringResource(R.string.project_url)
                )
            )
            Preference(
                icon = Icons.Default.BugReport,
                title = context.getString(R.string.label_issues),
                summary = context.getString(R.string.label_report_a_bug),
                intent = rememberIntent(
                    Intent.ACTION_VIEW,
                    stringResource(R.string.issues_url)
                )
            )
            Preference(
                icon = Icons.Default.Info,
                title = context.getString(R.string.label_version),
                summary = remember { "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})-${BuildConfig.BUILD_TYPE}" },
                intent = rememberIntent(
                    Intent.ACTION_VIEW,
                    "https://github.com/mkckr0/audio-share/releases/tag/v${BuildConfig.VERSION_NAME}"
                ),
            )
        }
    }
}

@Preview
@Composable
fun SettingsScreenPreview() {
    AppTheme {
        SettingsScreen()
    }
}