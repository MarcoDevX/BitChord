/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * BitChord - Playback Coordinator
 *
 * Coordina la reproducción entre Media3 (ExoPlayer via MediaController)
 * y Spotify App Remote SDK. Maneja el enrutamiento de comandos de reproducción
 * al reproductor apropiado basado en el tipo de pista.
 */
package com.music.bitchord.playback

import android.util.Log
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.music.bitchord.auth.spotify.SpotifyRemoteController
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.toSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.snapshots.snapshotFlow
import kotlin.system.nanoTime

/**
 * Estado del reproductor activo.
 */
enum class ActivePlayer {
    /** Media3/ExoPlayer (YouTube Music, archivos locales, etc.) */
    MEDIA3,
    /** Spotify App Remote (reproducción vía app oficial de Spotify) */
    SPOTIFY
}

/**
 * Coordina la reproducción entre Media3 y Spotify Remote.
 *
 * Responsabilidades:
 * - Rastrear qué reproductor está activo
 * - Enrutar comandos de reproducción al reproductor apropiado
 * - Proveer estado unificado para la UI (posición, duración, isPlaying, etc.)
 * - Manejar transiciones entre reproductores
 */
class PlaybackCoordinator(
    private val mediaController: MediaController?,
    private val spotifyController: SpotifyRemoteController,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope,
    /**
     * The playhead, shared with the UI. Updated by either Media3 (via the player's
     * position polling) or Spotify (via spotifyController.position flow) depending
     * on the active player. Must be the same PlaybackPosition used by rememberPlayerState.
     */
    private val sharedPosition: PlaybackPosition
) {

    companion object {
        private const val TAG = "PlaybackCoordinator"
    }

    // Estado actual del reproductor activo
    private var _activePlayer = MutableStateFlow<ActivePlayer>(ActivePlayer.MEDIA3)
    val activePlayer: StateFlow<ActivePlayer> = _activePlayer

    // Estado unificado de reproducción
    private var _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private var _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration

    private var _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong

    private var _isConnecting = MutableStateFlow(false)
    val isConnecting: StateFlow<Boolean> = _isConnecting

    private var _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    // Position as StateFlow for UI consumption, synced with shared PlaybackPosition
    private val _positionFlow = MutableStateFlow(sharedPosition.positionMs)
    val position: StateFlow<Long> = _positionFlow

    // Listener for MediaController events - updates state flows when player state changes
    private val mediaControllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            val song = mediaItem?.toSong()
            if (song != null) {
                // Update current song - this preserves Spotify metadata
                _currentSong.value = song
                Log.d(TAG, "onMediaItemTransition: ${song.videoId}, isSpotifyTrack=${song.isSpotifyTrack}")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // Update playing state directly
            if (_activePlayer.value == ActivePlayer.MEDIA3) {
                _isPlaying.value = isPlaying
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Duration can be retrieved from the current media item
            mediaController?.let { controller ->
                val dur = controller.duration
                if (dur > 0) _duration.value = dur
            }
        }

        override fun onEvents(p: androidx.media3.common.Player, events: Player.Events) {
            // Handle player events - update current song and duration
            // Position is already updated by rememberPlayerState -> player.position
            mediaController?.let { controller ->
                // Update current song from media item
                val item = controller.currentMediaItem
                if (item != null) {
                    _currentSong.value = item.toSong()
                }

                // Update duration
                val dur = controller.duration
                if (dur > 0) _duration.value = dur
            }
        }
    }

    init {
        // Initialize position flow from shared position
        _positionFlow.value = sharedPosition.positionMs

        // Register MediaController listener if available
        mediaController?.addListener(mediaControllerListener)

        // Initialize duration and current song from current media item
        mediaController?.let { controller ->
            val item = controller.currentMediaItem
            if (item != null) {
                _currentSong.value = item.toSong()
            }
            val dur = controller.duration
            if (dur > 0) {
                _duration.value = dur
            }
        }
    }

    // Synchronizar estado de Spotify con el coordinator
    private var spotifyStateJob = scope.launch {
        spotifyController.isPlaying.collect { isPlaying ->
            if (_activePlayer.value == ActivePlayer.SPOTIFY) {
                _isPlaying.value = isPlaying
            }
        }
    }

    private var spotifyPositionJob = scope.launch {
        spotifyController.position.collect { spotifyPos ->
            if (_activePlayer.value == ActivePlayer.SPOTIFY) {
                // Report to shared PlaybackPosition with current timestamp
                sharedPosition.report(spotifyPos, System.nanoTime(), _isPlaying.value)
                _positionFlow.value = sharedPosition.positionMs
            }
        }
    }

    private var spotifyDurationJob = scope.launch {
        spotifyController.duration.collect { duration ->
            if (_activePlayer.value == ActivePlayer.SPOTIFY) {
                _duration.value = duration
            }
        }
    }

    // Sync position.positionMs with _positionFlow when Media3 is active
    private var positionSyncJob = scope.launch {
        snapshotFlow { sharedPosition.positionMs }
            .collect { pos ->
                if (_activePlayer.value == ActivePlayer.MEDIA3) {
                    _positionFlow.value = pos
                }
            }
    }

    /**
     * Reproduce una lista de canciones.
     * Detecta si la primera canción es de Spotify y enruta al reproductor apropiado.
     */
    suspend fun playSongs(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String? = null,
        shuffle: Boolean = false
    ) {
        val firstSong = songs.getOrNull(startIndex)
        if (firstSong == null) {
            Log.w(TAG, "playSongs: lista vacía o índice inválido")
            return
        }

        if (firstSong.isSpotifyTrack) {
            // Reproducción vía Spotify App Remote
            playSpotifySongs(songs, startIndex, source, continuationToken)
        } else {
            // Reproducción vía Media3/ExoPlayer
            playMedia3Songs(songs, startIndex, source, continuationToken, shuffle)
        }
    }

    /**
     * Reproduce un contexto acotado (playlist, álbum, etc.).
     */
    suspend fun playBoundedContext(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?,
        shuffle: Boolean = false
    ) {
        val firstSong = songs.getOrNull(startIndex)
        if (firstSong == null) {
            Log.w(TAG, "playBoundedContext: lista vacía o índice inválido")
            return
        }

        if (firstSong.isSpotifyTrack) {
            playSpotifySongs(songs, startIndex, source, continuationToken)
        } else {
            playMedia3Songs(songs, startIndex, source, continuationToken, shuffle)
        }
    }

    /**
     * Reproduce canciones de Spotify usando el controlador remoto.
     */
    private fun playSpotifySongs(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?
    ) {
        val firstSong = songs[startIndex]

        // Transición: Pausar Media3 antes de cambiar a Spotify para evitar reproducción simultánea
        if (mediaController?.isPlaying == true) {
            mediaController.pause()
        }
        _activePlayer.value = ActivePlayer.SPOTIFY
        _currentSong.value = firstSong

        // Función para iniciar la reproducción de Spotify
        suspend fun startSpotifyPlayback() {
            if (!spotifyController.isConnected.value) {
                Log.w(TAG, "Spotify no está conectado, no se puede reproducir")
                _errorMessage.value = "Spotify is not connected"
                return
            }
            playSpotifyTrack(firstSong, songs, startIndex)
            Log.i(TAG, "Spotify playback iniciado")
        }

        // Conectar si no está conectado y no está en proceso de conexión
        when {
            spotifyController.isConnected.value -> {
                // Ya conectado - reproducir directamente
                scope.launch { startSpotifyPlayback() }
            }
            spotifyController.isConnecting.value -> {
                // Ya se está conectando - esperar a que termine
                _isConnecting.value = true
                scope.launch {
                    var retries = 0
                    val maxRetries = 60 // 6 segundos máximo
                    while (!spotifyController.isConnected.value && retries < maxRetries) {
                        delay(100)
                        retries++
                    }
                    _isConnecting.value = false

                    if (spotifyController.isConnected.value) {
                        playSpotifyTrack(firstSong, songs, startIndex)
                        Log.i(TAG, "Spotify conectado y reproducción iniciada")
                    } else {
                        Log.e(TAG, "Timeout de conexión a Spotify - error: ${spotifyController.errorMessage.value}")
                        _errorMessage.value = "Failed to connect to Spotify: ${spotifyController.errorMessage.value}"
                    }
                }
            }
            else -> {
                // No está conectado ni conectándose - iniciar conexión
                Log.i(TAG, "Conectando a Spotify para reproducción...")
                _isConnecting.value = true
                spotifyController.connect(lifecycleOwner)

                scope.launch {
                    var retries = 0
                    val maxRetries = 60 // 6 segundos máximo
                    while (!spotifyController.isConnected.value && retries < maxRetries) {
                        delay(100)
                        retries++
                    }
                    _isConnecting.value = false

                    if (spotifyController.isConnected.value) {
                        playSpotifyTrack(firstSong, songs, startIndex)
                        Log.i(TAG, "Spotify conectado y reproducción iniciada")
                    } else {
                        Log.e(TAG, "No se pudo conectar a Spotify para reproducción - error: ${spotifyController.errorMessage.value}")
                        _errorMessage.value = "Failed to connect to Spotify: ${spotifyController.errorMessage.value}"
                    }
                }
            }
        }
    }

    /**
     * Reproduce una pista específica de Spotify.
     */
    private fun playSpotifyTrack(song: Song, songs: List<Song>, index: Int) {
        if (!spotifyController.isConnected.value) return

        // Si tiene contextUri y contextIndex, usar reproducción contextual
        if (song.spotifyContextUri != null && song.spotifyContextIndex != null) {
            Log.i(TAG, "Reproduciendo Spotify track con contexto: ${song.spotifyContextUri} en índice ${song.spotifyContextIndex}")
            spotifyController.playFromContext(song.spotifyContextUri!!, song.spotifyContextIndex!!)
        } else if (song.spotifyUri != null) {
            // Reproducción directa por URI de track
            Log.i(TAG, "Reproduciendo Spotify track directo: ${song.spotifyUri}")
            spotifyController.playTrack(song.spotifyUri!!)
        } else {
            Log.w(TAG, "Spotify track sin URI válida: $song")
        }
    }

    /**
     * Reproduce canciones usando Media3/ExoPlayer.
     * Uses playSongs for radio/one-off playback, playBoundedContext for album/playlist playback.
     */
    suspend fun playMedia3Songs(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource? = null,
        continuationToken: String? = null,
        shuffle: Boolean = false
    ) {
        // Transición: Pausar Spotify antes de cambiar a Media3 para evitar reproducción simultánea
        if (spotifyController.isConnected.value) {
            spotifyController.pause()
        }
        _isConnecting.value = false // Reiniciar estado de conexión
        _activePlayer.value = ActivePlayer.MEDIA3
        _currentSong.value = songs.getOrNull(startIndex)

        // Use playBoundedContext if we have a source (bounded context playback for albums/playlists)
        // Otherwise use playSongs for radio/one-off playback
        if (source != null) {
            mediaController?.playBoundedContext(songs, startIndex, source, continuationToken, shuffle)
        } else {
            mediaController?.playSongs(songs, startIndex)
        }
    }

    /**
     * Internal implementation - calls MediaController methods directly.
     */
    private suspend fun playMedia3SongsInternal(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource?,
        continuationToken: String?,
        shuffle: Boolean = false
    ) {
        if (source != null) {
            mediaController?.playBoundedContext(songs, startIndex, source, continuationToken, shuffle)
        } else {
            mediaController?.playSongs(songs, startIndex)
        }
    }

    // Métodos de control delegados al reproductor activo

    fun play() {
        when (_activePlayer.value) {
            ActivePlayer.MEDIA3 -> mediaController?.play()
            ActivePlayer.SPOTIFY -> spotifyController.play()
        }
    }

    fun pause() {
        when (_activePlayer.value) {
            ActivePlayer.MEDIA3 -> mediaController?.pause()
            ActivePlayer.SPOTIFY -> spotifyController.pause()
        }
    }

    fun togglePlayPause() {
        when (_activePlayer.value) {
            ActivePlayer.MEDIA3 -> mediaController?.let {
                // MediaController has play/pause from Player interface
                if (it.isPlaying) it.pause() else it.play()
            }
            ActivePlayer.SPOTIFY -> spotifyController.togglePlayPause()
        }
    }

    fun seekTo(positionMs: Long) {
        val currentSong = _currentSong.value
        if (currentSong?.isSpotifyTrack == true) {
            spotifyController.seekTo(positionMs)
        } else {
            mediaController?.seekTo(positionMs)
        }
    }

    /**
     * Salta a la siguiente pista, enrutando a Spotify o Media3 según la pista actual.
     */
    fun skipToNext() {
        val currentSong = _currentSong.value
        if (currentSong?.isSpotifyTrack == true) {
            spotifyController.skipToNext()
        } else {
            mediaController?.seekToNextMediaItem()
        }
    }

    /**
     * Salta a la pista anterior, enrutando a Spotify o Media3 según la pista actual.
     */
    fun skipToPrevious() {
        val currentSong = _currentSong.value
        if (currentSong?.isSpotifyTrack == true) {
            spotifyController.skipToPrevious()
        } else {
            mediaController?.seekToPreviousMediaItem()
        }
    }

    /**
     * Determina si el botón "anterior" debería reiniciar desde el inicio.
     * - Para Media3: si la posición está más allá de maxSeekToPreviousPosition o no hay pista anterior
     * - Para Spotify: si la posición está después de 3 segundos (3000ms) ~ 10% del track
     *
     * Retorna true si debería reiniciar desde 0, false si debería ir a la pista anterior.
     */
    fun shouldPreviousRestart(): Boolean {
        val currentSong = _currentSong.value
        if (currentSong?.isSpotifyTrack == true) {
            val positionMs = _positionFlow.value.takeIf { it > 0 } ?: return true
            // 3 segundos es el umbral estándar de Spotify
            val restartThresholdMs = 3000L
            // Si posición > 3 segundos, reiniciar desde el inicio
            return positionMs > restartThresholdMs
        }
        val currentPos = mediaController?.currentPosition ?: 0L
        val maxSeekToPrevious = mediaController?.maxSeekToPreviousPosition ?: 0L
        val hasPrevious = mediaController?.hasPreviousMediaItem() ?: false
        // Si posición > maxSeekToPrevious o no hay pista anterior, reiniciar desde 0
        return currentPos > maxSeekToPrevious || !hasPrevious
    }

    /**
     * Cambia el reproductor activo manualmente (para testing o casos edge).
     */
    fun setActivePlayer(player: ActivePlayer) {
        _activePlayer.value = player
    }

    /**
     * Clears the previous queue's service and restart state before starting radio.
     * Only for Media3 - Spotify handles this internally.
     */
    suspend fun beginRadioQueue() {
        // Ensure Media3 is active
        if (_activePlayer.value != ActivePlayer.MEDIA3) {
            // Media3 operations require Media3 to be active; this is a no-op if Spotify is active
            // Radio is YouTube Music specific
        }
        mediaController?.beginRadioQueue()
    }

    /**
     * Flushes the current radio queue to disk before reporting that it started.
     * Only for Media3 - Spotify handles this internally.
     */
    suspend fun commitRadioQueue() {
        mediaController?.commitRadioQueue()
    }

    fun canPerformMedia3Operations(): Boolean = _activePlayer.value == ActivePlayer.MEDIA3

    /**
     * Starts YouTube Music radio - handles transition from Spotify if needed.
     * This is the high-level entry point for radio operations.
     * Radio is YouTube Music specific - Spotify does not have an equivalent feature.
     */
    suspend fun startRadio(
        seed: Song,
        related: List<Song>,
        onQueueUpdate: (Song, String?) -> Unit
    ) {
        // Transition to Media3 if Spotify is currently active
        if (_activePlayer.value == ActivePlayer.SPOTIFY) {
            spotifyController.pause()
            delay(300) // Brief pause to allow transition
        }
        _activePlayer.value = ActivePlayer.MEDIA3
        _currentSong.value = seed

        val c = mediaController ?: return
        c.beginRadioQueue()
        val currentIndex = c.currentMediaItemIndex
        val currentItem = c.currentMediaItem

        if (currentIndex >= 0 && currentItem?.mediaId == seed.videoId) {
            // Keep the current MediaItem itself untouched. Replacing it,
            // even with the same song, reparses the source at position
            // zero and audibly stops/restarts the track.
            // Station first, old tail after: removing first leaves the
            // current track briefly last, and AutoPlay answers that by
            // appending this same radio a second time.
            c.addMediaItems(currentIndex + 1, related.map { it.toMediaItem() })
            val oldTail = currentIndex + 1 + related.size
            if (oldTail < c.mediaItemCount) {
                c.removeMediaItems(oldTail, c.mediaItemCount)
            }
            if (currentIndex > 0) c.removeMediaItems(0, currentIndex)
            onQueueUpdate(seed, seed.videoId to seed.title)
        } else {
            c.playSongs(listOf(seed) + related, 0)
            onQueueUpdate(seed, null)
        }
        // Make this station — never the queue from before it — what a
        // fresh process restores, even if it is killed immediately.
        c.commitRadioQueue()
    }

    /**
     * Limpia recursos.
     */
    fun cleanup() {
        spotifyStateJob.cancel()
        spotifyPositionJob.cancel()
        spotifyDurationJob.cancel()
        positionSyncJob.cancel()
        mediaController?.removeListener(mediaControllerListener)
    }
}

/**
 * Factoría para crear PlaybackCoordinator.
 * Útil para inyección de dependencias y testing.
 */
class PlaybackCoordinatorFactory(
    private val mediaController: MediaController?,
    private val spotifyController: SpotifyRemoteController,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope,
    /**
     * The playhead, shared with the UI. Updated by either Media3 (via the player's
     * position polling) or Spotify (via spotifyController.position flow) depending
     * on the active player. Must be the same PlaybackPosition used by rememberPlayerState.
     */
    val sharedPosition: PlaybackPosition
) {
    fun create(): PlaybackCoordinator {
        return PlaybackCoordinator(mediaController, spotifyController, lifecycleOwner, scope, sharedPosition)
    }
}
