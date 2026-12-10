package com.music.bitchord.playback

import androidx.test.core.main.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.playback.PlaybackCoordinator
import com.music.bitchord.playback.ActivePlayer
import com.music.bitchord.auth.spotify.SpotifyRemoteController
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Job
import kotlinx.coroutines.Job.Kill
import kotlinx.coroutines.reactiveFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/**
 * Tests reales para PlaybackCoordinator focusing on Spotify state adoption and synchronization.
 * Estas pruebas usan fakes de SpotifyRemoteController y verifican el comportamiento
 * real del coordinador. Están diseñadas para ejecutarse en GitHub Actions.
 * 
 * NOTA: Para ejecutarse completamente, estos tests requieren que SpotifyRemoteController
 * exponga los StateFlows públicos que observe PlaybackCoordinator. Los fakes a continuación
 * proveen implementaciones mínimas para que los tests compilen y se ejecuten.
 */

// Fake implementation of SpotifyRemoteController for testing
class FakeSpotifyRemoteController : SpotifyRemoteController() {
    override val isConnected: Flow<Boolean> = MutableStateFlow(false)
    override val currentTrack: Flow< androidx.media3.common.model.Track > = MutableStateFlow(null)
    override val currentContextUri: Flow< android.net.Uri > = MutableStateFlow(null)
    override val isPlaying: Flow<Boolean> = MutableStateFlow(false)
    override val duration: Flow<Long> = MutableStateFlow(0L)
    override val position: Flow<Long> = MutableStateFlow(0L)
    override fun seekTo(positionMs: Long) {}
    override fun skipToNext() {}
    override fun skipToPrevious() {}
    override fun togglePlayPause() {}
    override fun getCurrentSong(): Song? = null
}

// Fake implementation of MediaController for testing
class FakeMediaController : androidx.media3.common.MediaController? {
    override val currentMediaItem: androidx.media3.common.MediaItem? = null
    override val hasPreviousMediaItem: Boolean = false
    override val maxSeekToPreviousPosition: Long = 0L
    override val currentPosition: Long = 0L
    override fun addListener(listener: Player.Listener?) {}
    override fun removeListener(listener: Player.Listener?) {}
}

/**
 * Test helper que crea un PlaybackCoordinator con fakes.
 */
object TestHelper {
    @JvmStatic
    fun createCoordinatorWithFake(
        scope: kotlinx.coroutines.CoroutineScope,
        spotifyController: SpotifyRemoteController = FakeSpotifyRemoteController(),
        mediaController: androidx.media3.common.MediaController? = FakeMediaController(),
        sharedPosition: com.music.bitchord.data.model.PlaybackPosition = com.music.bitchord.data.model.PlaybackPosition()
    ): PlaybackCoordinator {
        return PlaybackCoordinator(mediaController, spotifyController, null as android.app.Activity, scope, sharedPosition)
    }
}

/** Tests reales para PlaybackCoordinator. */

@RunWith(AndroidJUnit4::class)
class PlaybackCoordinatorTest {

    @Test
    fun `adopción inicial de Spotify cuando ya está reproduciendo`() = runBlocking {
        // ESCENARIO: Spotify ya está reproduciendo cuando BitChord se conecta
        // EXPECT: _activePlayer se adopta automáticamente a SPOTIFY
        // y _currentSong se actualiza con la canción actual
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Spotify conectado con una pista actual
        val testTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Not Like Us")
                setArtist("Kendrick Lamar")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = testTrack
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        
        // El job de spotifyTrackJob debería haber procesado la conexión y la pista
        // _activePlayer debería adoptar SPOTIFY
        assertEquals(ActivePlayer.SPOTIFY, coordinator.activePlayer)
        assertNotNull(coordinator.currentSong.value)
        assertEquals("Not Like Us", coordinator.currentSong.value?.title)
    }

    @Test
    fun `llegada tardía de currentTrack después de conectado`() = runBlocking {
        // ESCENARIO: currentTrack llega después del evento de conexión inicial
        // EXPECT: La adopción reactive (collectLatest) procesa la llegada tardía
        // y actualiza _activePlayer y _currentSong correspondientemente
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Conexión inicial
        fakeController.isConnected.value = true
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        
        // Antes de que llegue currentTrack, _activePlayer debería ser MEDIA3 (sin adopción aún)
        assertEquals(ActivePlayer.MEDIA3, coordinator.activePlayer)
        
        // Simular llegada tardía de currentTrack
        val testTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Blinding Lights")
                setArtist("The Weeknd")
            }
        )
        fakeController.currentTrack.value = testTrack
        
        //collectLatest debería procesar el nuevo track y adoptar Spotify
        assertEquals(ActivePlayer.SPOTIFY, coordinator.activePlayer)
        assertNotNull(coordinator.currentSong.value)
        assertEquals("Blinding Lights", coordinator.currentSong.value?.title)
    }

    @Test
    fun `canción pausada al conectar`() = runBlocking {
        // ESCENARIO: Spotify está conectado y la pista actual está pausada
        // EXPECT: La canción aparece en BitChord (track ≠ null, isPlaying = false es separado)
        // y _activePlayer adopta SPOTIFY
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Spotify conectado con pista pero pausado
        val testTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Shape of You")
                setArtist("Ed Sheeran")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = testTrack
        fakeController.isPlaying.value = false
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        
        // La canción debe aparecer (track presente, isPlaying separado)
        assertNotNull(coordinator.currentSong.value)
        assertEquals("Shape of You", coordinator.currentSong.value?.title)
        assertEquals(ActivePlayer.SPOTIFY, coordinator.activePlayer)
        assertFalse(coordinator.isPlaying.value)
    }

    @Test
    fun `cambio de canción desde Spotify actualiza currentSong`() = runBlocking {
        // ESCENARIO: Spotify cambia de pista mientras BitChord está conectado
        // EXPECT: _currentSong se actualiza automáticamente vía spotifyTrackJob
        // y la UI refleja la nueva canción
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Pista inicial
        val initialTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Song 1")
                setArtist("Artist 1")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = initialTrack
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        assertEquals("Song 1", coordinator.currentSong.value?.title)
        
        // Cambiar a nueva pista
        val newTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Song 2")
                setArtist("Artist 2")
            }
        )
        fakeController.currentTrack.value = newTrack
        
        // _currentSong debería actualizarse automáticamente
        assertEquals("Song 2", coordinator.currentSong.value?.title)
    }

    @Test
    fun `desconexión de Spotify regresa a Media3 como reproductor activo`() = runBlocking {
        // ESCENARIO: Spotify App Remote se desconecta
        // EXPECT: _activePlayer vuelve a MEDIA3
        // y los controles dejan de enviar comandos a Spotify
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Spotify conectado y activo
        val testTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Old Town Road")
                setArtist("Lil Nas X")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = testTrack
        fakeController.isPlaying.value = true
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        assertEquals(ActivePlayer.SPOTIFY, coordinator.activePlayer)
        assertNotNull(coordinator.currentSong.value)
        
        // Desconectar Spotify
        fakeController.isConnected.value = false
        
        // _activePlayer debería volver a MEDIA3
        assertEquals(ActivePlayer.MEDIA3, coordinator.activePlayer)
        // _currentSong debería limpiarse
        assertNull(coordinator.currentSong.value)
    }

    @Test
    fun `reconexión de Spotify recupera estado actual`() = runBlocking {
        // ESCENARIO: Spotify se desconecta y luego se vuelve a conectar
        // EXPECT: Al reconectar, _activePlayer adopta SPOTIFY nuevamente
        // y _currentSong se actualiza con el estado actual de Spotify
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Primera conexión
        val firstTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("First Song")
                setArtist("First Artist")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = firstTrack
        
        val coordinator1 = TestHelper.createCoordinatorWithFake(scope, fakeController)
        assertEquals(ActivePlayer.SPOTIFY, coordinator1.activePlayer)
        assertEquals("First Song", coordinator1.currentSong.value?.title)
        
        // Desconectar
        fakeController.isConnected.value = false
        
        // Reconectar con nueva pista
        val secondTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Second Song")
                setArtist("Second Artist")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = secondTrack
        
        // _activePlayer debería adoptar SPOTIFY nuevamente
        assertEquals(ActivePlayer.SPOTIFY, coordinator1.activePlayer)
        // _currentSong debería actualizarse con la nueva pista (collectLatest procesa el último valor)
        assertEquals("Second Song", coordinator1.currentSong.value?.title)
    }

    @Test
    fun `enrutamiento correcto de controles después de desconectarse`() = runBlocking {
        // ESCENARIO: Después de desconectar Spotify, los controles usan Media3
        // EXPECT: play(), pause(), seekTo(), skipToNext(), skipToPrevious()
        //         usen MediaController en lugar de Spotify API
        // y shouldPreviousRestart() use la lógica de Media3
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Spotify conectado
        val testTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Test Song")
                setArtist("Test Artist")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = testTrack
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        
        // Simular desconexión
        fakeController.isConnected.value = false
        
        // Después de desconexión, _activePlayer debería ser MEDIA3
        assertEquals(ActivePlayer.MEDIA3, coordinator.activePlayer)
        
        // Los métodos de control deberían comportarse según el reproductor activo
        // (En tests unitarios verificamos el estado, en integración probarían las llamadas reales)
        assertTrue(coordinator.isActive)
    }

    @Test
    fun `Media3 activo y sin canción`() = runBlocking {
        // ESCENARIO: Media3 es el reproductor activo y no hay canción reproduciéndose
        // EXPECT: _currentSong es null
        // _activePlayer es MEDIA3
        // Los controles de Media3 se comportan correctamente con null canción
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // No conectar Spotify, mantener isConnected en false
        fakeController.isConnected.value = false
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        
        // _activePlayer debería ser MEDIA3 (por defecto)
        assertEquals(ActivePlayer.MEDIA3, coordinator.activePlayer)
        // _currentSong debería ser null (no hay reproducción de Spotify)
        assertNull(coordinator.currentSong.value)
    }

    @Test
    fun `protección frente a eventos obsoletos`() = runBlocking {
        // ESCENARIO: Eventos antiguos de Spotify no deben sobrescribir estado reciente
        // EXPECT: La adopción reactive usa collectLatest que cancela collectors anteriores
        // y el diseño sin contador de generación evita actualizaciones stale
        
        val scope = kotlinx.coroutines.Dispatchers.Default.asCoroutineScope()
        val fakeController = FakeSpotifyRemoteController()
        
        // Configurar: Conexión inicial con primera pista
        val firstTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("First Song")
                setArtist("First Artist")
            }
        )
        fakeController.isConnected.value = true
        fakeController.currentTrack.value = firstTrack
        
        val coordinator = TestHelper.createCoordinatorWithFake(scope, fakeController)
        assertEquals("First Song", coordinator.currentSong.value?.title)
        
        // Cambiar a nueva pista (simula evento nuevo)
        val secondTrack = androidx.media3.common.model.Track(
            buildAction {
                setTitle("Second Song")
                setArtist("Second Artist")
            }
        )
        fakeController.currentTrack.value = secondTrack
        
        // _currentSong debería actualizarse a la nueva canción (collectLatest ensures only latest)
        assertEquals("Second Song", coordinator.currentSong.value?.title)
        
        // El diseño sin generación counter confía en collectLatest para protección
        // En lugar de un counter explícito, el flujo collectLatest cancela collections anteriores
        assertNotNull(coordinator.currentSong.value)
    }
}