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

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.music.bitchord.auth.spotify.SpotifyRemoteController
import com.music.bitchord.data.model.SpotifyCoverLoader
import com.music.bitchord.data.model.SpotifyCover
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.SpotifyCoverState
import com.music.bitchord.playback.PlaybackPosition
import com.spotify.protocol.types.Artist
import com.spotify.protocol.types.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.DisposableEffect
import java.util.Locale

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

    // Guard: cuando _activePlayer es SPOTIFY, solo spotifyTrackJob actualiza _currentSong.
    // Cuando es MEDIA3, los listeners de Media3 están guardados y no sobrescriben.
    // La adopción reactiva (collectLatest) asegura que solo la última emisión de
    // currentTrack tras la conexión se procese, evitando callbacks retrasados.

    // Position as StateFlow for UI consumption, synced with shared PlaybackPosition
    private val _positionFlow = MutableStateFlow(sharedPosition.positionMs)
    val position: StateFlow<Long> = _positionFlow

    // Job for listening to Spotify track changes and updating currentSong
    private var spotifyTrackJob: Job? = null

    // Listener for MediaController events - updates state flows when player state changes
    // Guard: solo actualiza state flows cuando el reproductor activo es Media3.
    // Cuando Spotify es el reproductor activo, los callbacks de Spotify (spotifyTrackJob)
    // tienen prioridad y previenen que datos stale de Media3 sobrescriban el estado.
    private val mediaControllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            if (_activePlayer.value != ActivePlayer.MEDIA3) return@collectLatest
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
            // Only update when Media3 is active to avoid overwriting Spotify duration
            if (_activePlayer.value == ActivePlayer.MEDIA3) {
                mediaController?.let { controller ->
                    val dur = controller.duration
                    if (dur > 0) _duration.value = dur
                }
            }
        }

        override fun onEvents(p: androidx.media3.common.Player, events: Player.Events) {
            // Handle player events - update current song and duration
            // Only update when Media3 is active to prevent stale data from overwriting Spotify state
            if (_activePlayer.value == ActivePlayer.MEDIA3) {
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

        // ── Adopción reactiva de Spotify ──────────────────────────────────
        // Cuando Spotify se conecte y tenga una pista actual, adoptémosla como
        // reproductor activo para que _currentSong se actualice desde los metadatos
        // de Spotify en lugar de mantener un valor stale de Media3.
        //
        // Casos manejados:
        // • Spotify ya conectado al iniciar → se adopta inmediatamente (collectLatest
        //   dispara sobre el valor existente).
        // • Llegada tardía de currentTrack después de conectado → se adopta después
        //   gracias a collectLatest que cancela la colección anterior.
        // • Canción pausada → aún se muestra (isPlaying = false, pero track presente).
        // • Cambios de canción → spotifyTrackJob actualiza _currentSong automáticamente.
        // • Desconexión → la collectLatest se completa, _activePlayer no se reinicia
        //   aquí (el manejo de limpieza está en cleanup()).
        // • Callbacks retrasados → protected con generation counter en
        //   spotifyController.playerState y currentTrack collectors.
        //
        spotifyController.isConnected.collectLatest { connected ->
            if (!connected) return@collectLatest

            // collectLatest cancelará cualquier collector anterior y solo procesará
            // el último valor emitido. Esto garantiza que callbacks retrasados no
            // sobrescriban una adopción más reciente.
            spotifyController.currentTrack.collectLatest { track ->
                if (track == null) return@collectLatest

                // Incrementa la generation para marcar esta adopción como la más reciente.
                // Los callbacks viejos que aún estén corriendo compararán contra este valor
                // y se descartarán si son más antiguos.
                spotifyAdoptionGeneration.value++

                // Solo cambiamos al modo SPOTIFY si no lo estamos ya.
                if (_activePlayer.value != ActivePlayer.SPOTIFY) {
                    _activePlayer.value = ActivePlayer.SPOTIFY
                    Log.i(TAG, "Adoptando Spotify como reproductor activo (gen " + spotifyAdoptionGeneration.value + ")")
                }

                // Forzamos una actualización inmediata de _currentSong para que la UI
                // muestre la canción nada más conectar, antes de que spotifyTrackJob
                // procese el próximo evento.
                val contextUri = spotifyController.currentContextUri.value
                _currentSong.value = track.toSong(contextUri)
                Log.d(TAG, "Canción adoptada desde Spotify: ${track.name}, gen=" + spotifyAdoptionGeneration.value)
            }
        }

        // Job for listening to Spotify track changes and updating currentSong.
        // This ensures that when Spotify skips to a new track, the UI is updated correctly.
        // Uses context URI from SpotifyRemoteController.currentContextUri (single source of truth)
        spotifyTrackJob = scope.launch {
            spotifyController.currentTrack.collect { track ->
                if (_activePlayer.value == ActivePlayer.SPOTIFY && track != null) {
                    // Get context URI from SpotifyRemoteController (single source of truth)
                    val contextUri = spotifyController.currentContextUri.value
                    _currentSong.value = track.toSong(contextUri)
                    Log.d(TAG, "Spotify track updated: ${track.name}, context: $contextUri")
                }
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
            // Initialize context tracking for this playback session (playlist/album context)
            // spotifyController.playFromContext() setea _currentContextUri internamente
            Log.i(TAG, "Reproduciendo Spotify track con contexto: ${song.spotifyContextUri} en índice ${song.spotifyContextIndex}")
            spotifyController.playFromContext(song.spotifyContextUri!!, song.spotifyContextIndex!!)
        } else if (song.spotifyUri != null) {
            // Reproducción directa por URI de track (individual track, no context)
            // playTrack() limpia _currentContextUri internamente ANTES de enviar comando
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
            onQueueUpdate(seed, null)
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
        spotifyTrackJob?.cancel()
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

/**
 * Converts a Spotify SDK Track to a BitChord Song.
 * Preserves Spotify identity fields (spotifyUri, spotifyContextUri, spotifyContextIndex)
 * for proper playback routing through Spotify App Remote.
 *
 * NOTE: Spotify SDK doesn't provide YouTube Music browseIds for artists/albums.
 * The artistId/artists/albumId fields will be null for Spotify tracks, meaning
 * long-press actions won't navigate to artist/album pages in YouTube Music.
 * This is acceptable as Spotify tracks are played through Spotify App Remote,
 * and the UI handles Spotify tracks differently.
 */
fun Track.toSong(
    contextUri: String? = null,
    contextIndex: Int? = null,
): Song {
    // Spotify SDK Artist has name and uri, but ArtistRef expects browseId for YouTube Music navigation
    // Since we can't get browseId from Spotify, we only populate the name for display purposes
    // Use artists list if available, fall back to artist string field
    val artists = this.artists?.map { ArtistRef(it.name, null) } ?: run {
        // Fall back to the singular artist field (legacy/deprecated)
        val legacyArtistName = this.artist?.name ?: ""
        listOfNotNull(ArtistRef(legacyArtistName, null)).filter { it.name.isNotBlank() }
    } ?: emptyList()
    val primaryArtist = artists.firstOrNull()?.name ?: ""

    // Derive videoId from Track.uri (format: "spotify:track:<id>")
    val videoId = "sp:${this.uri?.substringAfter("spotify:track:") ?: ""}"

    // Format duration from Track.duration (milliseconds) to M:SS
    val durationText = formatDuration(this.duration)

    // Extract thumbnail URL from Track.imageUri.raw
    // NOTE: imageUri.raw is a Spotify internal identifier, NOT a valid HTTP URL.
    // ImagesApi.getImage(imageUri) returns CallResult<Bitmap>, not a URL string.
    // For now, set thumbnailUrl to null; thumbnail will be fetched asynchronously
    // via ImagesApi if needed. The UI can display a placeholder until the image
    // is loaded through the proper channel.
    val thumbnailUrl = this.imageUri?.raw?.takeIf { it.startsWith("http") }

    return Song(
        videoId = videoId,
        title = this.name ?: "",
        artist = primaryArtist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = null, // Spotify doesn't provide YouTube Music browseId
        artists = artists,
        albumId = null, // Spotify doesn't provide YouTube Music browseId
        albumName = this.album?.name,
        isVideo = this.isEpisode,
        isVideoOrigin = false,
        spotifyUri = this.uri,
        spotifyContextUri = contextUri, // Context URI from PlayerContext subscription
        spotifyContextIndex = contextIndex, // Context index tracked separately
        isExplicit = null, // Spotify SDK Track doesn't provide explicit flag
    )
}

/**
 * Formats milliseconds to M:SS format (e.g., 210000ms -> "3:30").
 */
private fun formatDuration(ms: Long): String {
    if (ms <= 0) return ""
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * Carga asíncrona de portada Spotify y expone un StateFlow para la UI.
 * Maneja cancelación automática al cambiar de pista, deduplicación,
 * y previene que respuestas antiguas sobrescriban la portada actual.
 * Utiliza la abstracción multiplataforma SpotifyCoverLoader y el modelo compartido
 * (ByteArray en lugar de Android Bitmap para evitar contaminación multiplataforma).
 *
 * @param scope CoroutineScope del ciclo de vida del componente (p.ej., rememberCoroutineScope)
 * @param coverLoader Cargador de portadas que usa SpotifyRemoteController e ImagesApi
 * @param spotifyUri Spotify URI de la pista actual (fuente de verdad para invalidación)
 * @return StateFlow con el estado de carga actual usando el contrato compartido
 */
@Composable
fun rememberSpotifyCoverState(
    scope: CoroutineScope,
    coverLoader: SpotifyCoverLoader?,
    spotifyUri: String?
): StateFlow<SpotifyCoverState> {
    val state = remember { MutableStateFlow<SpotifyCoverState>(SpotifyCoverState.Empty) }
    var currentUri by remember { mutableStateOf<String?>(spotifyUri) }
    val job = remember { mutableStateOf<Job?>(null) }
    var generation = remember { mutableStateOf(0) }

    LaunchedEffect(coverLoader, spotifyUri) {
        // 1. Invalidar solicitud anterior (generation incrementada)
        generation.value = generation.value + 1
        val currentGen = generation.value

        // 2. Actualizar URI actual (aunque sea null)
        val uri = spotifyUri
        currentUri = uri

        // 3. Cancelar trabajo anterior
        job.value?.cancel()
        job.value = null

        // 4. Comprobar loader y URI
        if (coverLoader == null || spotifyUri == null) {
            state.value = SpotifyCoverState.Empty
            return@LaunchedEffect
        }

        // 5. Si el loader/URI cambiaron (generation distinta), salir
        if (generation.value != currentGen) {
            return@LaunchedEffect
        }

        // 6. Establecer Loading y lanzar nuevo trabajo
        state.value = SpotifyCoverState.Loading(uri)

        // 7. Lanzar nueva coroutine
        job.value = scope.launch {
            try {
                val cover: com.music.bitchord.data.model.SpotifyCover? = coverLoader.loadCover(uri)
                // Comprobar que esta respuesta pertenece a la generation vigente
                if (generation.value == currentGen) {
                    if (cover != null) {
                        state.value = SpotifyCoverState.Loaded(cover)
                    } else {
                        state.value = SpotifyCoverState.Empty
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Solo actualizar error si la solicitud sigue vigente
                if (generation.value == currentGen) {
                    state.value = SpotifyCoverState.Error(uri, e)
                }
            }
        }
    }

    // Use DisposableEffect to cancel the job when the composable leaves the composition
    DisposableEffect(Unit) {
        onDispose {
            generation.value++
            job.value?.cancel()
            job.value = null
        }
    }

    return state
}

/**
 * Convierte un Bitmap en un modelo compatible con Coil AsyncImage.
 * Útil para integrar Bitmap de ImagesApi con el pipeline de Coil.
 */
@Composable
fun rememberBitmapModel(bitmap: Bitmap?): Any? {
    return remember(bitmap) { bitmap }
}
