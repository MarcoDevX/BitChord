package com.music.bitchord.playback

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spotify.protocol.types.Artist
import com.spotify.protocol.types.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake Spotify port: no Spotify SDK connection or Android Context is required. */
private class FakeSpotifyPlaybackController : SpotifyPlaybackController {
    val connected = MutableStateFlow(false)
    val connecting = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val track = MutableStateFlow<Track?>(null)
    val contextUri = MutableStateFlow<String?>(null)
    val playing = MutableStateFlow(false)
    val trackDuration = MutableStateFlow(0L)
    val trackPosition = MutableStateFlow(0L)

    override val isConnected: StateFlow<Boolean> = connected
    override val isConnecting: StateFlow<Boolean> = connecting
    override val errorMessage: StateFlow<String?> = error
    override val currentTrack: StateFlow<Track?> = track
    override val currentContextUri: StateFlow<String?> = contextUri
    override val isPlaying: StateFlow<Boolean> = playing
    override val duration: StateFlow<Long> = trackDuration
    override val position: StateFlow<Long> = trackPosition

    var connectCalls = 0
    var playCalls = 0
    var pauseCalls = 0
    var togglePlayPauseCalls = 0
    var seekToCallCount = 0
    var skipToNextCallCount = 0
    var skipToPreviousCallCount = 0
    var playFromContextCalls = 0
    var playTrackCalls = 0

    override fun connect(lifecycleOwner: LifecycleOwner) {
        connectCalls++
    }

    override fun play() {
        playCalls++
    }

    override fun pause() {
        pauseCalls++
    }

    override fun togglePlayPause() {
        togglePlayPauseCalls++
    }

    override fun seekTo(positionMs: Long) {
        seekToCallCount++
    }

    override fun skipToNext() {
        skipToNextCallCount++
    }

    override fun skipToPrevious() {
        skipToPreviousCallCount++
    }

    override fun playFromContext(contextUri: String, index: Int) {
        playFromContextCalls++
    }

    override fun playTrack(trackUri: String) {
        playTrackCalls++
    }
}

/** Fake Media3 port: records every command sent by PlaybackCoordinator. */
private class FakePlaybackMediaController : PlaybackMediaController {
    override var currentMediaItem: MediaItem? = null
    override var duration: Long = 0L
    override var isPlaying: Boolean = false
    override var currentPosition: Long = 0L
    override var maxSeekToPreviousPosition: Long = 0L
    override var currentMediaItemIndex: Int = -1
    override var mediaItemCount: Int = 0

    private val listeners = linkedSetOf<PlaybackMediaController.Listener>()

    var playCalls = 0
    var pauseCalls = 0
    var seekToCallCount = 0
    var skipToNextCallCount = 0
    var skipToPreviousCallCount = 0
    var addMediaItemsCalls = 0
    var removeMediaItemsCalls = 0
    var playSongsCalls = 0
    var playBoundedContextCalls = 0
    var beginRadioQueueCalls = 0
    var commitRadioQueueCalls = 0

    override fun hasPreviousMediaItem(): Boolean = currentMediaItemIndex > 0

    override fun addListener(listener: PlaybackMediaController.Listener) {
        listeners += listener
    }

    override fun removeListener(listener: PlaybackMediaController.Listener) {
        listeners -= listener
    }

    override fun play() {
        playCalls++
        isPlaying = true
    }

    override fun pause() {
        pauseCalls++
        isPlaying = false
    }

    override fun seekTo(positionMs: Long) {
        seekToCallCount++
    }

    override fun seekToNextMediaItem() {
        skipToNextCallCount++
    }

    override fun seekToPreviousMediaItem() {
        skipToPreviousCallCount++
    }

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        addMediaItemsCalls++
        mediaItemCount += mediaItems.size
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        removeMediaItemsCalls++
        mediaItemCount = (mediaItemCount - (toIndex - fromIndex)).coerceAtLeast(0)
    }

    override suspend fun playSongs(songs: List<com.music.bitchord.data.model.Song>, startIndex: Int) {
        playSongsCalls++
    }

    override suspend fun playBoundedContext(
        songs: List<com.music.bitchord.data.model.Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?,
        shuffle: Boolean,
    ) {
        playBoundedContextCalls++
    }

    override suspend fun beginRadioQueue() {
        beginRadioQueueCalls++
    }

    override suspend fun commitRadioQueue() {
        commitRadioQueueCalls++
    }

    fun emitIsPlayingChanged(value: Boolean) {
        listeners.forEach { it.onIsPlayingChanged(value) }
    }
}

private class CoordinatorFixture(
    val spotify: FakeSpotifyPlaybackController = FakeSpotifyPlaybackController(),
    val media3: FakePlaybackMediaController = FakePlaybackMediaController(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry(this)
    }

    val coordinator = PlaybackCoordinator(
        mediaController = media3,
        spotifyController = spotify,
        lifecycleOwner = lifecycleOwner,
        scope = scope,
        sharedPosition = PlaybackPosition(),
    )

    fun close() {
        coordinator.cleanup()
        scope.cancel()
    }
}

private fun spotifyTrack(title: String, artistName: String): Track {
    val artist = Artist(artistName, "spotify:artist:test")
    val trackId = title.lowercase().replace(" ", "-")
    return Track(
        artist,
        listOf(artist),
        null,
        180_000L,
        title,
        "spotify:track:$trackId",
        null,
        false,
        false,
    )
}

@RunWith(AndroidJUnit4::class)
class PlaybackCoordinatorTest {

    @Test
    fun `adopta Spotify si ya esta conectado al crear el coordinador`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Not Like Us", "Kendrick Lamar")
            playing.value = true
            trackDuration.value = 279_000L
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Not Like Us" }
            }
            assertEquals("Kendrick Lamar", fixture.coordinator.currentSong.value?.artist)
            assertTrue(fixture.coordinator.isPlaying.value)
            assertEquals(279_000L, fixture.coordinator.duration.value)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `adopta una pista que llega despues de conectar Spotify`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply { connected.value = true }
        val fixture = CoordinatorFixture(spotify)

        try {
            assertEquals(ActivePlayer.MEDIA3, fixture.coordinator.activePlayer.value)
            spotify.track.value = spotifyTrack("Blinding Lights", "The Weeknd")

            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Blinding Lights" }
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `mantiene visible la pista de Spotify cuando esta pausada`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Shape of You", "Ed Sheeran")
            playing.value = false
            trackDuration.value = 233_000L
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Shape of You" }
            }

            assertFalse(fixture.coordinator.isPlaying.value)
            assertEquals(233_000L, fixture.coordinator.duration.value)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `recupera la pista actual despues de reconectar Spotify`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("First Song", "First Artist")
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "First Song" }
            }

            spotify.connected.value = false
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.MEDIA3 }
                fixture.coordinator.currentSong.first { it == null }
            }

            // Actualizar la pista mientras está desconectado no debe reactivar Spotify.
            spotify.track.value = spotifyTrack("Second Song", "Second Artist")
            assertEquals(ActivePlayer.MEDIA3, fixture.coordinator.activePlayer.value)

            spotify.connected.value = true
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Second Song" }
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `actualiza la cancion cuando Spotify cambia de pista`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Song One", "Artist One")
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.currentSong.first { it?.title == "Song One" }
            }
            spotify.track.value = spotifyTrack("Song Two", "Artist Two")
            withTimeout(3_000L) {
                fixture.coordinator.currentSong.first { it?.title == "Song Two" }
            }
            assertEquals(ActivePlayer.SPOTIFY, fixture.coordinator.activePlayer.value)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `al desconectar Spotify vuelve a Media3 y limpia la pista remota`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Current Song", "Current Artist")
            playing.value = true
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Current Song" }
            }

            spotify.connected.value = false

            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.MEDIA3 }
                fixture.coordinator.currentSong.first { it == null }
            }
            assertFalse(fixture.coordinator.isPlaying.value)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `enruta los controles al reproductor activo y regresa a Media3 al desconectar`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Routing Test", "Test Artist")
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Routing Test" }
            }

            fixture.coordinator.seekTo(12_000L)
            fixture.coordinator.skipToNext()
            fixture.coordinator.skipToPrevious()
            fixture.coordinator.play()
            fixture.coordinator.pause()
            fixture.coordinator.togglePlayPause()

            assertEquals(1, spotify.seekToCallCount)
            assertEquals(1, spotify.skipToNextCallCount)
            assertEquals(1, spotify.skipToPreviousCallCount)
            assertEquals(1, spotify.playCalls)
            assertEquals(1, spotify.pauseCalls)
            assertEquals(1, spotify.togglePlayPauseCalls)
            assertEquals(0, fixture.media3.seekToCallCount)
            assertEquals(0, fixture.media3.skipToNextCallCount)
            assertEquals(0, fixture.media3.skipToPreviousCallCount)

            spotify.connected.value = false
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.MEDIA3 }
            }

            fixture.coordinator.seekTo(24_000L)
            fixture.coordinator.skipToNext()
            fixture.coordinator.skipToPrevious()
            fixture.coordinator.play()
            fixture.coordinator.pause()
            fixture.coordinator.togglePlayPause()

            // Spotify counters must not increase after the active player switches back.
            assertEquals(1, spotify.seekToCallCount)
            assertEquals(1, spotify.skipToNextCallCount)
            assertEquals(1, spotify.skipToPreviousCallCount)
            assertEquals(1, spotify.playCalls)
            assertEquals(1, spotify.pauseCalls)
            assertEquals(1, spotify.togglePlayPauseCalls)
            assertEquals(1, fixture.media3.seekToCallCount)
            assertEquals(1, fixture.media3.skipToNextCallCount)
            assertEquals(1, fixture.media3.skipToPreviousCallCount)
            assertEquals(2, fixture.media3.playCalls) // play() + toggle from paused state
            assertEquals(1, fixture.media3.pauseCalls)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `eventos de Media3 no sobrescriben el estado cuando Spotify esta activo`() = runBlocking {
        val spotify = FakeSpotifyPlaybackController().apply {
            connected.value = true
            track.value = spotifyTrack("Spotify Song", "Spotify Artist")
            playing.value = true
        }
        val fixture = CoordinatorFixture(spotify)

        try {
            withTimeout(3_000L) {
                fixture.coordinator.activePlayer.first { it == ActivePlayer.SPOTIFY }
                fixture.coordinator.currentSong.first { it?.title == "Spotify Song" }
            }

            fixture.media3.emitIsPlayingChanged(false)

            assertEquals("Spotify Song", fixture.coordinator.currentSong.value?.title)
            assertTrue(fixture.coordinator.isPlaying.value)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `Media3 permanece como reproductor activo si no hay pista Spotify`() = runBlocking {
        val fixture = CoordinatorFixture()

        try {
            assertEquals(ActivePlayer.MEDIA3, fixture.coordinator.activePlayer.value)
            assertNull(fixture.coordinator.currentSong.value)
            fixture.coordinator.seekTo(5_000L)
            assertEquals(1, fixture.media3.seekToCallCount)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `shouldPreviousRestart usa los limites de Media3 cuando Media3 esta activo`() = runBlocking {
        val fixture = CoordinatorFixture()

        try {
            fixture.media3.currentPosition = 8_000L
            fixture.media3.maxSeekToPreviousPosition = 5_000L
            fixture.media3.currentMediaItemIndex = 1
            assertTrue(fixture.coordinator.shouldPreviousRestart())

            fixture.media3.currentPosition = 2_000L
            assertFalse(fixture.coordinator.shouldPreviousRestart())
        } finally {
            fixture.close()
        }
    }
}
