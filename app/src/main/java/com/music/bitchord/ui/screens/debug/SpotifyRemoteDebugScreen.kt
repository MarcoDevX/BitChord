/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * BitChord - Pantalla de Debug para Spotify App Remote
 *
 * ESTA PANTALLA SOLO ESTÁ DISPONIBLE EN COMPILACIONES DEBUG.
 * No debe incluirse en builds de producción.
 *
 * Referencias oficiales:
 * - https://developer.spotify.com/documentation/android
 * - https://developer.spotify.com/documentation/android/tutorials/getting-started
 */
package com.music.bitchord.ui.screens.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.auth.spotify.SpotifyRemoteController
import com.music.bitchord.BuildConfig
import com.music.bitchord.ui.icons.SfIcons
import com.spotify.protocol.types.Track

private val GAP = 8.dp

/**
 * Pantalla de debug para controlar Spotify App Remote.
 * Solo disponible cuando BuildConfig.SHOW_SPOTIFY_DEBUG_SCREEN es true.
 * Normalmente solo se habilita en builds debug.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyRemoteDebugScreen(
    controller: SpotifyRemoteController,
    lifecycleOwner: LifecycleOwner,
    onNavigateUp: () -> Unit
) {
    // Verificación correcta del modo debug
    if (!BuildConfig.DEBUG || !BuildConfig.SHOW_SPOTIFY_DEBUG_SCREEN) {
        // No debería mostrarse nunca, pero por seguridad
        onNavigateUp()
        return
    }

    val isConnected by controller.isConnected.collectAsStateWithLifecycle()
    val isConnecting by controller.isConnecting.collectAsStateWithLifecycle()
    val errorMessage by controller.errorMessage.collectAsStateWithLifecycle()
    val currentTrack by controller.currentTrack.collectAsStateWithLifecycle()
    val playerState by controller.playerState.collectAsStateWithLifecycle()

    // Lifecycle cleanup: disconnect when leaving the screen
    DisposableEffect(controller) {
        onDispose {
            controller.disconnect()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.spotify_remote_debug_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = SfIcons.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
        ) {
            // Estado de conexión
            ConnectionStatusCard(
                isConnected = isConnected,
                isConnecting = isConnecting,
                errorMessage = errorMessage,
                onConnect = { controller.connect(lifecycleOwner) },
                onDisconnect = { controller.disconnect() }
            )

            Spacer(modifier = Modifier.height(GAP))

            // Estado del reproductor
            PlayerStateCard(
                isPlaying = playerState?.isPaused == false,
                onToggle = { controller.togglePlayPause() },
                onPlay = { controller.play() },
                onPause = { controller.pause() },
                onNext = { controller.skipToNext() },
                onPrevious = { controller.skipToPrevious() }
            )

            Spacer(modifier = Modifier.height(GAP))

            // Información de la pista actual
            CurrentTrackCard(
                track = currentTrack,
                onClear = { controller.disconnect() }
            )

            Spacer(modifier = Modifier.height(GAP))

            // Controles avanzados
            AdvancedControlsCard(
                controller = controller
            )
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    isConnected: Boolean,
    isConnecting: Boolean,
    errorMessage: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val buttonColors = ButtonDefaults.buttonColors(
        containerColor = if (isConnected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.primary
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isConnected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.spotify_remote_connection_status),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(4.dp))

            // Estado de conexión con detalles
            Text(
                text = when {
                    isConnecting -> stringResource(R.string.spotify_remote_connecting)
                    isConnected -> stringResource(R.string.spotify_remote_connected)
                    else -> stringResource(R.string.spotify_remote_disconnected)
                },
                color = when {
                    isConnecting -> MaterialTheme.colorScheme.onPrimaryContainer
                    isConnected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            // Mostrar mensaje de error si existe
            if (errorMessage != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { if (!isConnected && !isConnecting) onConnect() else onDisconnect() },
                    enabled = !isConnecting,
                    colors = buttonColors ?: ButtonDefaults.buttonColors(
                        containerColor = if (isConnected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(when {
                        isConnecting -> stringResource(R.string.spotify_remote_connecting)
                        isConnected -> stringResource(R.string.spotify_remote_disconnect)
                        else -> stringResource(R.string.spotify_remote_connect)
                    })
                }

                // Cancel button: only visible when connecting
                if (isConnecting) {
                    TextButton(
                        onClick = { onDisconnect() },
                        enabled = isConnecting
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerStateCard(
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.spotify_remote_player_controls),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))

            // Estado del reproductor
            Text(
                text = if (isPlaying) stringResource(R.string.spotify_remote_playing) else stringResource(R.string.spotify_remote_paused),
                style = MaterialTheme.typography.bodyMedium,
                color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Botón Previous
                TextButton(onClick = onPrevious) {
                    Text(stringResource(R.string.spotify_remote_prev))
                }
                Spacer(modifier = Modifier.width(8.dp))
                // Botón Play
                TextButton(onClick = onPlay) {
                    Text(stringResource(R.string.spotify_remote_play))
                }
                Spacer(modifier = Modifier.width(8.dp))
                // Botón Pause / Play toggle
                TextButton(onClick = onToggle) {
                    Text(if (isPlaying) stringResource(R.string.spotify_remote_pause) else stringResource(R.string.spotify_remote_play))
                }
                Spacer(modifier = Modifier.width(8.dp))
                // Botón Next
                TextButton(onClick = onNext) {
                    Text(stringResource(R.string.spotify_remote_next))
                }
            }
        }
    }
}

@Composable
private fun CurrentTrackCard(
    track: Track?,
    onClear: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.spotify_remote_current_track),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (track != null) {
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = track.artists.joinToString(", ") { it.name },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(onClick = onClear) {
                    Text(stringResource(R.string.spotify_remote_clear_credentials))
                }
            } else {
                Text(
                    text = stringResource(R.string.spotify_remote_no_track_selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AdvancedControlsCard(
    controller: SpotifyRemoteController
) {
    var showPlaylists by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.spotify_remote_advanced_controls),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.spotify_remote_advanced_controls_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = {
                    controller.getPlayerState()
                }
            ) {
                Text(stringResource(R.string.spotify_remote_refresh_state))
            }
        }
    }
}
