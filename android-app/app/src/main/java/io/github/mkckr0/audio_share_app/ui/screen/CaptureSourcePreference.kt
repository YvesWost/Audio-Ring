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
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.AppSettingsKeys
import io.github.mkckr0.audio_share_app.model.SendSource
import io.github.mkckr0.audio_share_app.model.appSettingsDataStore
import io.github.mkckr0.audio_share_app.service.CaptureService
import io.github.mkckr0.audio_share_app.ui.base.Preference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Capture (outgoing audio) selector. It belongs to the listen tab because the
 * listening side is the one that feeds audio to its receivers.
 */
@Composable
fun CaptureSourcePreference(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sendSource by remember { mutableStateOf(SendSource.OFF) }
    var showSendDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        sendSource = context.appSettingsDataStore.data.first()[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)]
            ?: SendSource.OFF
    }

    val startCapture = { source: String, data: Intent?, resultCode: Int ->
        scope.launch {
            // Persist the source first: the session reads it when it
            // (re)starts and advertises the capture capability.
            context.appSettingsDataStore.edit { preferences ->
                preferences[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)] = source
            }
            sendSource = source
            val intent = Intent(context, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_SOURCE, source)
                if (data != null) {
                    putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(CaptureService.EXTRA_RESULT_DATA, data)
                }
            }
            ContextCompat.startForegroundService(context, intent)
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

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = context.getString(R.string.label_send_to_pc),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
        )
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
    }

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
