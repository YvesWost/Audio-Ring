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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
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
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.NetworkConfigKeys
import io.github.mkckr0.audio_share_app.model.getInteger
import io.github.mkckr0.audio_share_app.model.networkConfigDataStore
import io.github.mkckr0.audio_share_app.service.AudioPlayer
import io.github.mkckr0.audio_share_app.service.SessionManager
import io.github.mkckr0.audio_share_app.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Connect tab: dial a peer's listen port. Host and port are independent from
 * the values used by the listen tab, so the two roles keep their own settings.
 */
class ConnectViewModel(application: Application) : AndroidViewModel(application) {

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

    fun save(host: String, port: Int): Job {
        return viewModelScope.launch {
            getApplication<Application>().networkConfigDataStore.edit {
                it[stringPreferencesKey(NetworkConfigKeys.MODE)] = SessionManager.MODE_CONNECT
                it[stringPreferencesKey(NetworkConfigKeys.HOST)] = host
                it[intPreferencesKey(NetworkConfigKeys.PORT)] = port
            }
        }
    }
}

/**
 * Listen tab: open a local port and serve any number of receivers. Capture
 * options live here because this side is the one that sends audio out.
 */
class ListenViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface UiState {
        data object Loading : UiState
        data class Success(val port: Int) : UiState
    }

    val uiState: StateFlow<UiState> = application.networkConfigDataStore.data.map {
        UiState.Success(
            port = it[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)]
                ?: application.getInteger(R.integer.default_port)
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = UiState.Loading,
    )

    fun save(port: Int): Job {
        return viewModelScope.launch {
            getApplication<Application>().networkConfigDataStore.edit {
                it[stringPreferencesKey(NetworkConfigKeys.MODE)] = SessionManager.MODE_LISTEN
                it[intPreferencesKey(NetworkConfigKeys.LISTEN_PORT)] = port
            }
        }
    }
}

@Composable
fun ConnectScreen(viewModel: ConnectViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = context as MainActivity
    val scope = rememberCoroutineScope()
    val startedState = rememberPlaybackStarted()
    val started by startedState

    when (val uiState = viewModel.uiState.collectAsStateWithLifecycle().value) {
        ConnectViewModel.UiState.Loading -> {}
        is ConnectViewModel.UiState.Success -> {
            var host by remember(uiState.host) { mutableStateOf(uiState.host) }
            var port by remember(uiState.port) { mutableStateOf(uiState.port.toString()) }
            val isHostError = host.isEmpty()
            val isPortError = port.isEmpty()

            SessionLayout(
                title = context.getString(R.string.label_tab_connect),
                hint = context.getString(R.string.label_connect_hint),
                started = started,
                controls = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = {
                                if (it.isEmpty() || !it.contains(Regex("\\s"))) {
                                    host = it
                                }
                            },
                            enabled = !started,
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
                            enabled = !started,
                            isError = isPortError,
                            label = { Text(context.getString(R.string.label_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.3f),
                        )
                    }
                },
                onToggle = {
                    if (isHostError || isPortError) {
                        return@SessionLayout
                    }
                    scope.launch {
                        if (started) {
                            activity.awaitMediaController().stop()
                        } else {
                            try {
                                viewModel.save(host, port.toInt()).join()
                                activity.awaitMediaController().play()
                            } catch (_: NumberFormatException) {
                                return@launch
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
fun ListenScreen(viewModel: ListenViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = context as MainActivity
    val scope = rememberCoroutineScope()
    val startedState = rememberPlaybackStarted()
    val started by startedState

    when (val uiState = viewModel.uiState.collectAsStateWithLifecycle().value) {
        ListenViewModel.UiState.Loading -> {}
        is ListenViewModel.UiState.Success -> {
            var port by remember(uiState.port) { mutableStateOf(uiState.port.toString()) }
            val isPortError = port.isEmpty()

            SessionLayout(
                title = context.getString(R.string.label_tab_listen),
                hint = context.getString(R.string.label_listen_hint),
                started = started,
                controls = {
                    OutlinedTextField(
                        value = port,
                        onValueChange = {
                            if (it.isEmpty() || it.isDigitsOnly() && it.toInt() in 1..65535) {
                                port = it
                            }
                        },
                        enabled = !started,
                        isError = isPortError,
                        label = { Text(context.getString(R.string.label_listen_port)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                accessory = { CaptureSourcePreference() },
                onToggle = {
                    if (isPortError) {
                        return@SessionLayout
                    }
                    scope.launch {
                        if (started) {
                            activity.awaitMediaController().stop()
                        } else {
                            viewModel.save(port.toInt()).join()
                            activity.awaitMediaController().play()
                        }
                    }
                },
            )
        }
    }
}

/** Vertical rhythm shared by the connect and listen tabs. */
@Composable
private fun SessionLayout(
    title: String,
    hint: String,
    started: Boolean,
    controls: @Composable () -> Unit,
    accessory: (@Composable () -> Unit)? = null,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1.15f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text = title, style = MaterialTheme.typography.titleLarge)
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            controls()
            IconButton(onClick = onToggle, modifier = Modifier.size(80.dp)) {
                Icon(
                    imageVector = if (started) Icons.Default.PauseCircle else Icons.Default.PlayCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (started) {
                Text(
                    text = context.getString(R.string.label_session_running),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        accessory?.invoke()

        OutlinedCard(modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 240.dp)) {
            SelectionContainer {
                Text(
                    text = AudioPlayer.message.ifEmpty { context.getString(R.string.label_idle) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
        }
    }
}

/** Tracks the shared media session's play/pause state across both tabs. */
@Composable
private fun rememberPlaybackStarted(): State<Boolean> {
    val activity = LocalContext.current as MainActivity
    val scope = rememberCoroutineScope()
    var started by remember { mutableStateOf(false) }

    LifecycleStartEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                started = playWhenReady
            }
        }
        scope.launch {
            activity.awaitMediaController().run {
                started = playWhenReady
                addListener(listener)
            }
        }
        onStopOrDispose {
            scope.launch {
                activity.awaitMediaController().removeListener(listener)
            }
        }
    }

    return remember { derivedStateOf { started } }
}
