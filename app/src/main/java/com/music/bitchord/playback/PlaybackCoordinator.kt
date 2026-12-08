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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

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
    private val scope: CoroutineScope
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

    private var _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position

    private var _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration

    private var _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private var _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Listener for MediaController events - updates state flows when player state changes
    private val mediaControllerListener = object : Player.Listener {
        override fun onMediaItemChange(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            val song = mediaItem?.toSong()
            if (song != null) {
                // Update current song - this preserves Spotify metadata
                _currentSong.value = song
                Log.d(TAG, "onMediaItemChange: ${song.videoId}, isSpotifyTrack=${song.isSpotifyTrack}")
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
            // Handle player events - update position, duration, current song
            mediaController?.let { controller ->
                // Update position
                val pos = controller.currentPosition
                _position.value = pos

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
        // Register MediaController listener if available
        mediaController?.addListener(mediaControllerListener)

        // Initialize position/duration from current media item
        mediaController?.let { controller ->
            val item = controller.currentMediaItem
            if (item != null) {
                _currentSong.value = item.toSong()
            }
            val dur = controller.duration
            if (dur > 0) {
                _duration.value = dur
            }
            _position.value = controller.currentPosition
        }
    }

    // Job that polls position while playing (for smooth progress updates)
    // Only active for Media3 - Spotify has its own interpolation in SpotifyRemoteController
    private var positionPollJob = scope.launch {
        while (isActive) {
            val activePlayer = _activePlayer.value
            if (activePlayer == ActivePlayer.MEDIA3 && _isPlaying.value) {
                val pos = mediaController?.currentPosition ?: 0L
                _position.value = pos
            }
            // Delay for all playback modes (100ms polling interval)
            kotlinx.coroutines.delay(100)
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
        spotifyController.position.collect { position ->
            if (_activePlayer.value == ActivePlayer.SPOTIFY) {
                _position.value = position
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
            mediaController?.playBoundedContext(songs, startIndex, source, continuationToken, shuffle)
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

        // Conectar si no está conectado
        if (!spotifyController.isConnected.value && !spotifyController.isConnecting.value) {
            Log.i(TAG, "Conectando a Spotify para reproducción...")
            spotifyController.connect(lifecycleOwner)

            // Esperar a que se conecte y luego reproducir
            scope.launch {
                var retries = 0
                val maxRetries = 60 // 6 segundos máximo
                while (!spotifyController.isConnected.value && retries < maxRetries) {
                    kotlinx.coroutines.delay(100)
                    retries++
                }

                if (spotifyController.isConnected.value) {
                    _activePlayer.value = ActivePlayer.SPOTIFY
                    _currentSong.value = firstSong
                    playSpotifyTrack(firstSong, songs, startIndex)
                    Log.i(TAG, "Spotify conectado y reproducción iniciada")
                } else {
                    Log.e(TAG, "No se pudo conectar a Spotify para reproducción - error: ${spotifyController.errorMessage.value}")
                    _errorMessage.value = "Failed to connect to Spotify: ${spotifyController.errorMessage.value}"
                }
            }
        } else if (spotifyController.isConnected.value) {
            _activePlayer.value = ActivePlayer.SPOTIFY
            _currentSong.value = firstSong
            playSpotifyTrack(firstSong, songs, startIndex)
        } else {
            Log.e(TAG, "Conexión a Spotify en estado inválido: connected=${spotifyController.isConnected.value}, connecting=${spotifyController.isConnecting.value}")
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
     */
    private suspend fun playMedia3Songs(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?,
        shuffle: Boolean = false
    ) {
        _activePlayer.value = ActivePlayer.MEDIA3
        _currentSong.value = songs.getOrNull(startIndex)

        mediaController?.playBoundedContext(songs, startIndex, source, continuationToken, shuffle)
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
            val position = position.value.takeIf { it > 0 } ?: return true
            // 3 segundos es el umbral estándar de Spotify
            val restartThresholdMs = 3000L
            // Si posición > 3 segundos, reiniciar desde el inicio
            return position > restartThresholdMs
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
     * Limpia recursos.
     */
    fun cleanup() {
        positionPollJob.cancel()
        spotifyStateJob.cancel()
        spotifyPositionJob.cancel()
        spotifyDurationJob.cancel()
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
    private val scope: CoroutineScope
) {
    fun create(): PlaybackCoordinator {
        return PlaybackCoordinator(mediaController, spotifyController, lifecycleOwner, scope)
    }
}
