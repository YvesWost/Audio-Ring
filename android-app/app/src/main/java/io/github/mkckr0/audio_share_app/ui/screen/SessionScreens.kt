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

import android.app.Application
import android.content.Intent
import android.media.AudioTrack
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.text.isDigitsOnly
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.AppSettingsKeys
import io.github.mkckr0.audio_share_app.model.AudioConfigKeys
import io.github.mkckr0.audio_share_app.model.NetworkConfigKeys
import io.github.mkckr0.audio_share_app.model.SendSource
import io.github.mkckr0.audio_share_app.model.appSettingsDataStore
import io.github.mkckr0.audio_share_app.model.getFloat
import io.github.mkckr0.audio_share_app.model.getInteger
import io.github.mkckr0.audio_share_app.model.networkConfigDataStore
import io.github.mkckr0.audio_share_app.service.AudioPlayer
import io.github.mkckr0.audio_share_app.service.CaptureService
import io.github.mkckr0.audio_share_app.service.SessionManager
import io.github.mkckr0.audio_share_app.service.SoundMeter
import io.github.mkckr0.audio_share_app.ui.MainActivity
import io.github.mkckr0.audio_share_app.ui.base.ConfigGroup
import io.github.mkckr0.audio_share_app.ui.base.SliderConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Listen page: open a local port, serve receivers and send microphone or
 * device audio. Independent from the receive page; both can run at once
 * toward different endpoints.
 */
class ListenViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface UiState {
        data object Loading : UiState
        data class Success(val listenPort: Int) : UiState
    }

    val uiState: StateFlow<UiState> = application.networkConfigDataStore.data.map {
        UiState.Success(
            listenPort = it[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)]
                ?: application.getInteger(R.integer.default_port),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = UiState.Loading,
    )

    fun saveListen(port: Int, enabled: Boolean): Job {
        return viewModelScope.launch {
            getApplication<Application>().networkConfigDataStore.edit {
                it[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)] = port
                it[booleanPreferencesKey(NetworkConfigKeys.LISTEN_ENABLED)] = enabled
            }
        }
    }
}

@Composable
fun ListenScreen(viewModel: ListenViewModel = viewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listenOn = SessionManager.listenRunning

    when (val uiState = viewModel.uiState.collectAsStateWithLifecycle().value) {
        ListenViewModel.UiState.Loading -> {}
        is ListenViewModel.UiState.Success -> {
            var listenPort by remember(uiState.listenPort) { mutableStateOf(uiState.listenPort.toString()) }
            val isListenPortError = listenPort.isEmpty()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = context.getString(R.string.label_tab_listen),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = context.getString(R.string.label_session_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RoleSwitchRow(
                            title = context.getString(R.string.label_tab_listen),
                            hint = context.getString(R.string.label_listen_hint),
                            checked = listenOn,
                            enabled = true,
                            onCheckedChange = { on ->
                                if (on) {
                                    if (isListenPortError) {
                                        return@RoleSwitchRow
                                    }
                                    scope.launch {
                                        val port = listenPort.toInt()
                                        viewModel.saveListen(port, true).join()
                                        val sendSource = context.appSettingsDataStore.data.first()[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)]
                                            ?: SendSource.OFF
                                        SessionManager.startListen(
                                            context,
                                            SessionManager.Config(
                                                mode = SessionManager.MODE_LISTEN,
                                                host = "",
                                                port = port,
                                                sendEnabled = sendSource != SendSource.OFF,
                                            ),
                                        )
                                    }
                                } else {
                                    scope.launch {
                                        viewModel.saveListen(listenPort.toIntOrNull() ?: 65530, false)
                                        SessionManager.stopListen()
                                        // Capture only feeds the listen leg.
                                        context.startService(Intent(context, CaptureService::class.java).apply {
                                            action = CaptureService.ACTION_STOP
                                        })
                                    }
                                }
                            },
                        )
                        OutlinedTextField(
                            value = listenPort,
                            onValueChange = {
                                if (it.isEmpty() || it.isDigitsOnly() && it.toInt() in 1..65535) {
                                    listenPort = it
                                }
                            },
                            enabled = !listenOn,
                            isError = isListenPortError,
                            label = { Text(context.getString(R.string.label_listen_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        CaptureSourcePreference()
                        if (listenOn) {
                            Text(
                                text = context.getString(R.string.label_session_running),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                SoundChartCard(SoundMeter.capture)

                StatusCard()
            }
        }
    }
}

/**
 * Receive page: dial a listener and play its audio. Driven by the media
 * session so the notification / quick settings tile keep working; pausing
 * here never touches the listen leg.
 */
class ReceiveViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface UiState {
        data object Loading : UiState
        data class Success(val host: String, val port: Int) : UiState
    }

    val uiState: StateFlow<UiState> = application.networkConfigDataStore.data.map {
        UiState.Success(
            host = it[stringPreferencesKey(NetworkConfigKeys.HOST)]
                ?: application.getString(R.string.default_host),
            port = it[intPreferencesKey(NetworkConfigKeys.PORT)]
                ?: application.getInteger(R.integer.default_port),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = UiState.Loading,
    )

    fun saveConnect(host: String, port: Int, enabled: Boolean): Job {
        return viewModelScope.launch {
            getApplication<Application>().networkConfigDataStore.edit {
                it[stringPreferencesKey(NetworkConfigKeys.HOST)] = host
                it[intPreferencesKey(NetworkConfigKeys.PORT)] = port
                it[booleanPreferencesKey(NetworkConfigKeys.CONNECT_ENABLED)] = enabled
            }
        }
    }
}

@Composable
fun ReceiveScreen(viewModel: ReceiveViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = context as MainActivity
    val scope = rememberCoroutineScope()
    val receiveOn = SessionManager.connectRunning

    when (val uiState = viewModel.uiState.collectAsStateWithLifecycle().value) {
        ReceiveViewModel.UiState.Loading -> {}
        is ReceiveViewModel.UiState.Success -> {
            var host by remember(uiState.host) { mutableStateOf(uiState.host) }
            var port by remember(uiState.port) { mutableStateOf(uiState.port.toString()) }
            val isHostError = host.isEmpty()
            val isPortError = port.isEmpty()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = context.getString(R.string.label_tab_receive),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = context.getString(R.string.label_session_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RoleSwitchRow(
                            title = context.getString(R.string.label_tab_receive),
                            hint = context.getString(R.string.label_connect_hint),
                            checked = receiveOn,
                            enabled = true,
                            onCheckedChange = { on ->
                                if (on) {
                                    if (isHostError || isPortError) {
                                        return@RoleSwitchRow
                                    }
                                    scope.launch {
                                        viewModel.saveConnect(host, port.toInt(), true).join()
                                        activity.awaitMediaController().play()
                                    }
                                } else {
                                    scope.launch {
                                        viewModel.saveConnect(host, port.toIntOrNull() ?: 65530, false)
                                        activity.awaitMediaController().pause()
                                    }
                                }
                            },
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            OutlinedTextField(
                                value = host,
                                onValueChange = {
                                    if (it.isEmpty() || !it.contains(Regex("\\s"))) {
                                        host = it
                                    }
                                },
                                enabled = !receiveOn,
                                isError = isHostError,
                                label = { Text(context.getString(R.string.label_host)) },
                                singleLine = true,
                                modifier = Modifier.weight(0.7f),
                            )
                            OutlinedTextField(
                                value = port,
                                onValueChange = {
                                    if (it.isEmpty() || it.isDigitsOnly() && it.toInt() in 1..65535) {
                                        port = it
                                    }
                                },
                                enabled = !receiveOn,
                                isError = isPortError,
                                label = { Text(context.getString(R.string.label_port)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(0.3f),
                            )
                        }
                        if (receiveOn) {
                            Text(
                                text = context.getString(R.string.label_session_running),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        ConfigGroup(context.getString(R.string.label_audio_track)) {
                            SliderConfig(
                                key = AudioConfigKeys.VOLUME,
                                title = context.getString(R.string.label_volume_linear_gain),
                                valueFormatter = { "%1.2f".format(it) },
                                defaultValue = context.getFloat(R.string.default_volume),
                                valueRange = AudioTrack.getMinVolume()..AudioTrack.getMaxVolume(),
                                step = 0.01f,
                            )
                            SliderConfig(
                                key = AudioConfigKeys.BUFFER_SCALE,
                                title = context.getString(R.string.label_buffer_scale),
                                valueFormatter = { "%1.0fx".format(it) },
                                defaultValue = context.getFloat(R.string.default_buffer_scale),
                                valueRange = 1f..10f,
                                step = 1f,
                            )
                        }
                        ConfigGroup(context.getString(R.string.label_audio_effect)) {
                            SliderConfig(
                                key = AudioConfigKeys.LOUDNESS_ENHANCER,
                                title = context.getString(R.string.label_loudness_enhancer),
                                valueFormatter = { "%1.0fmB".format(it) },
                                defaultValue = context.getFloat(R.string.default_loudness_enhancer),
                                valueRange = 0f..3000f,
                                step = 100f,
                            )
                        }
                    }
                }

                SoundChartCard(SoundMeter.receive)

                StatusCard()
            }
        }
    }
}

@Composable
private fun SoundChartCard(channel: SoundMeter.Channel) {
    val context = LocalContext.current
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = context.getString(R.string.label_sound_chart),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = context.getString(R.string.label_sound_chart_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SoundChart(channel)
        }
    }
}

@Composable
private fun StatusCard() {
    val context = LocalContext.current
    OutlinedCard(modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)) {
        SelectionContainer {
            Text(
                text = AudioPlayer.message.ifEmpty { context.getString(R.string.label_idle) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            )
        }
    }
}

@Composable
private fun RoleSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}
