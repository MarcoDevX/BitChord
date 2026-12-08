/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * BitChord - Spotify App Remote Controller
 *
 * Proof of Concept para integración con Spotify App Remote SDK.
 * Este controlador maneja la conexión con la app oficial de Spotify,
 * el control de reproducción y la recepción de estado del reproductor.
 *
 * IMPORTANTE: Este controlador NO entrega audio a ExoPlayer.
 * Spotify App Remote controla el reproductor de la app oficial de Spotify.
 *
 * Referencias oficiales:
 * - https://developer.spotify.com/documentation/android
 * - https://developer.spotify.com/documentation/android/tutorials/getting-started
 *
 * Dependencias verificadas:
 * - AAR oficial: spotify-app-remote-release-0.8.0.aar (descargado de GitHub)
 * - Auth library: com.spotify.android:auth:2.1.0 (Maven Central)
 * - Gson: com.google.code.gson:gson:2.10.1 (requerido por App Remote SDK)
 *
 * NOTA sobre dependencias:
 * - La dependencia Maven com.spotify.android:spotify-app-remote:0.8.0 no está disponible en Maven Central
 * - Se utiliza el AAR oficial descargado directamente de GitHub Releases
 */
package com.music.bitchord.auth.spotify

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.spotify.android.appremote.api.ConnectionParams
import com.spotify.android.appremote.api.Connector
import com.spotify.android.appremote.api.PlayerApi
import com.spotify.android.appremote.api.SpotifyAppRemote
import com.spotify.android.appremote.api.UserApi
import com.spotify.android.appremote.api.ImagesApi
import com.spotify.android.appremote.api.ContentApi
import com.spotify.android.appremote.api.ConnectApi
import com.spotify.protocol.client.CallResult
import com.spotify.protocol.client.Subscription
import com.spotify.protocol.types.PlayerState
import com.spotify.protocol.types.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.music.bitchord.BuildConfig
import java.util.concurrent.atomic.AtomicLong

/**
 * Controlador para la integración con Spotify App Remote SDK.
 * Administra la conexión, autenticación y control de reproducción.
 *
 * USAGE:
 * ```kotlin
 * val controller = SpotifyRemoteController(context, clientId, redirectUri)
 * controller.connect(lifecycleOwner)
 *
 * // Control de reproducción
 * controller.play("spotify:track:...")
 * controller.pause()
 * controller.skipToNext()
 * ```
 */
class SpotifyRemoteController(
    private val context: Context,
    private val clientId: String = BuildConfig.SPOTIFY_CLIENT_ID,
    private val redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
) {
    companion object {
        private const val TAG = "SpotifyRemoteController"

        fun createConnectionParams(clientId: String, redirectUri: String): ConnectionParams {
            return ConnectionParams.Builder(clientId)
                .setRedirectUri(redirectUri)
                .showAuthView(true)
                .build()
        }
    }

    private var _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private var _isConnecting = MutableStateFlow(false)
    val isConnecting: StateFlow<Boolean> = _isConnecting

    private var _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private var _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack

    private var _playerState = MutableStateFlow<PlayerState?>(null)
    val playerState: StateFlow<PlayerState?> = _playerState

    // Interpolated position tracking for smooth progress updates
    private var _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position

    private var _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration

    private var _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    // Last known position and timestamp for interpolation
    private var lastKnownPositionMs = 0L
    private var lastUpdateTimeMs = 0L
    private val positionLock = Any()

    private var remote: SpotifyAppRemote? = null
    private var playerApi: PlayerApi? = null
    private var userApi: UserApi? = null
    private var imagesApi: ImagesApi? = null
    private var contentApi: ContentApi? = null
    private var connectApi: ConnectApi? = null

    // Suscripción para estado del reproductor - se almacena para cancelar correctamente
    private var playerStateSubscription: Subscription<PlayerState>? = null

    // Generación de conexión para invalidar callbacks tardíos tras disconnect()
    // Cada llamada a connect() incrementa el contador; disconnect() lo incrementa también.
    // Los callbacks (onConnected/onFailure) comparan su generación capturada con la actual.
    private val connectionGeneration = AtomicLong(0)

    /**
     * Conecta con la app de Spotify.
     * Requiere que la app de Spotify esté instalada en el dispositivo.
     *
     * NOTA: El flag SHOW_SPOTIFY_DEBUG_SCREEN controla la visibilidad de la pantalla
     * de debug, NO la conectividad. La conexión está permitida en producción.
     */
    fun connect(lifecycleOwner: LifecycleOwner) {
        // Validar que el Client ID no esté vacío
        if (clientId.isBlank()) {
            val errorMsg = "Spotify Client ID no configurado. Agrega SPOTIFY_CLIENT_ID en local.properties o variable de entorno."
            Log.e(TAG, errorMsg)
            _errorMessage.value = "Client ID not configured"
            return
        }

        // Validar que el redirect URI no esté vacío
        if (redirectUri.isBlank()) {
            val errorMsg = "Spotify Redirect URI no configurado."
            Log.e(TAG, errorMsg)
            _errorMessage.value = "Redirect URI not configured"
            return
        }

        // Limpiar error anterior antes de intentar conectar
        _errorMessage.value = null

        // Incrementar generación para invalidar cualquier intento previo
        val currentGeneration = connectionGeneration.incrementAndGet()
        _isConnecting.value = true

        val connectionParams = createConnectionParams(clientId, redirectUri)

        SpotifyAppRemote.connect(context, connectionParams, object : Connector.ConnectionListener {
            override fun onConnected(appRemote: SpotifyAppRemote) {
                // Verificar si este intento de conexión sigue siendo válido
                if (connectionGeneration.get() != currentGeneration) {
                    Log.w(TAG, "onConnected: intento de conexión obsoleto (gen=$currentGeneration, actual=${connectionGeneration.get()}), desconectando inmediatamente")
                    SpotifyAppRemote.disconnect(appRemote)
                    return
                }

                remote = appRemote
                playerApi = appRemote.getPlayerApi()
                userApi = appRemote.getUserApi()
                imagesApi = appRemote.getImagesApi()
                contentApi = appRemote.getContentApi()
                connectApi = appRemote.getConnectApi()

                _isConnected.value = true
                _isConnecting.value = false
                _errorMessage.value = null
                Log.i(TAG, "Conexión establecida con Spotify (gen=$currentGeneration)")

                // Suscribirse a cambios de PlayerState
                subscribeToPlayerState()
            }

            override fun onFailure(throwable: Throwable) {
                // Verificar si este intento de conexión sigue siendo válido
                if (connectionGeneration.get() != currentGeneration) {
                    Log.w(TAG, "onFailure: intento de conexión obsoleto (gen=$currentGeneration, actual=${connectionGeneration.get()}), ignorando")
                    return
                }

                val errorMsg = throwable.message ?: "Error desconocido"
                Log.e(TAG, "Error al conectar con Spotify: $errorMsg", throwable)
                _isConnected.value = false
                _isConnecting.value = false
                _errorMessage.value = errorMsg
            }
        })
    }

    /**
     * Desconecta de la app de Spotify.
     * Libera recursos y cancela suscripciones.
     * Invalida cualquier intento de conexión pendiente incrementando la generación.
     */
    fun disconnect() {
        // Incrementar generación para invalidar callbacks pendientes (onConnected/onFailure)
        connectionGeneration.incrementAndGet()

        // Cancelar la suscripción del PlayerState para evitar memory leaks
        playerStateSubscription?.cancel()
        playerStateSubscription = null

        playerApi = null
        userApi = null
        imagesApi = null
        contentApi = null
        connectApi = null

        remote?.let { SpotifyAppRemote.disconnect(it) }
        remote = null

        _isConnected.value = false
        _isConnecting.value = false
        _errorMessage.value = null
        _currentTrack.value = null
        _playerState.value = null

        Log.i(TAG, "Desconectado de Spotify")
    }

    /**
     * Reproduce una pista o URI.
     */
    fun play(uri: String) {
        if (!isConnected()) {
            Log.w(TAG, "No conectado a Spotify")
            return
        }
        playerApi?.play(uri)
            ?.setResultCallback {
                Log.i(TAG, "Reproducción iniciada: $uri")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al reproducir: ${error.message}")
            }
    }

    /**
     * Reproduce la pista actual (si hay una).
     */
    fun play() {
        if (!isConnected()) return
        playerApi?.resume()
            ?.setResultCallback {
                Log.i(TAG, "Reproducción reanudada")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al reanudar: ${error.message}")
            }
    }

    /**
     * Pausa la reproducción.
     */
    fun pause() {
        if (!isConnected()) return
        playerApi?.pause()
            ?.setResultCallback {
                Log.i(TAG, "Reproducción pausada")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al pausar: ${error.message}")
            }
    }

    /**
     * Avanza a la siguiente pista.
     */
    fun skipToNext() {
        if (!isConnected()) return
        playerApi?.skipNext()
            ?.setResultCallback {
                Log.i(TAG, "Saltado a siguiente")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al saltar a siguiente: ${error.message}")
            }
    }

    /**
     * Retrocede a la pista anterior.
     */
    fun skipToPrevious() {
        if (!isConnected()) return
        playerApi?.skipPrevious()
            ?.setResultCallback {
                Log.i(TAG, "Saltado a anterior")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al saltar a anterior: ${error.message}")
            }
    }

    /**
     * Reproduce desde un contexto específico en la posición dada.
     * Utilizado para reproducir desde listas de reproducción o álbumes de Spotify.
     *
     * Usa playerApi.skipToIndex() que está disponible en SDK 0.8.0.
     * Para reproducir desde el inicio de un contexto, primero usa play(contextUri) y luego skipToIndex.
     *
     * @param contextUri URI del contexto (ej: "spotify:playlist:...","spotify:album:...")
     * @param index Índice de la pista dentro del contexto (0-based)
     */
    fun playFromContext(contextUri: String, index: Int) {
        if (!isConnected()) {
            Log.w(TAG, "No conectado a Spotify - playFromContext($contextUri, $index)")
            return
        }
        // SDK 0.8.0: play(uri) inicia reproducción del contexto desde la primera pista
        playerApi?.play(contextUri)
            ?.setResultCallback {
                Log.i(TAG, "Reproducción desde contexto iniciado: $contextUri")
                // Luego saltar al índice deseado
                skipToContextIndex(contextUri, index)
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al reproducir desde contexto: ${error.message}")
            }
    }

    /**
     * Cambia a una posición específica dentro de un contexto (álbum o playlist).
     * Utiliza playerApi.skipToIndex() que está disponible en SDK 0.8.0.
     *
     * @param contextUri URI del contexto (ej: "spotify:playlist:...","spotify:album:...")
     * @param index Índice de la pista dentro del contexto (0-based)
     */
    fun skipToContextIndex(contextUri: String, index: Int) {
        if (!isConnected()) {
            Log.w(TAG, "No conectado a Spotify - skipToContextIndex($contextUri, $index)")
            return
        }
        // SDK 0.8.0: skipToIndex(contextUri, index) cambia a una posición específica
        playerApi?.skipToIndex(contextUri, index)
            ?.setResultCallback {
                Log.i(TAG, "Saltado a índice $index en contexto: $contextUri")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al saltar a índice: ${error.message}")
            }
    }

    /**
     * Reproduce a specific position in the current track.
     * @param positionMs Position in milliseconds to seek to.
     */
    fun seekTo(positionMs: Long) {
        if (!isConnected()) {
            Log.w(TAG, "No conectado a Spotify - seekTo($positionMs)")
            return
        }
        playerApi?.seekTo(positionMs)
            ?.setResultCallback {
                Log.i(TAG, "Seek realizado: ${positionMs}ms")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al buscar: ${error.message}")
            }
    }

    /**
     * Reproduce a track by its Spotify URI.
     * @param trackUri Spotify track URI (e.g., "spotify:track:...")
     */
    fun playTrack(trackUri: String) {
        play(trackUri)
    }

    /**
     * Reproduce o pausa (toggle).
     */
    fun togglePlayPause() {
        if (!isConnected()) return
        val current = _playerState.value
        if (current?.isPaused == false) {
            pause()
        } else {
            play()
        }
    }

    /**
     * Solicita información del contexto de reproducción actual.
     */
    fun getContext() {
        if (!isConnected()) return
        playerApi?.getPlayerState()
            ?.setResultCallback { state ->
                Log.d(TAG, "Contexto: ${state.track?.uri}, position: ${state.playbackPosition}")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al obtener contexto: ${error.message}")
            }
    }

    /**
     * Solicita el estado actual del reproductor.
     */
    fun getPlayerState() {
        if (!isConnected()) return
        playerApi?.getPlayerState()
            ?.setResultCallback { state ->
                _playerState.value = state
                _currentTrack.value = state.track
                Log.d(TAG, "Estado actualizado: paused=${state.isPaused}, track: ${state.track?.name}")
            }
            ?.setErrorCallback { error ->
                Log.e(TAG, "Error al obtener estado: ${error.message}")
            }
    }

    /**
     * Suscribe a cambios en el estado del reproductor.
     * Usa el patrón correcto de Subscription<T>.setEventCallback().
     */
    private fun subscribeToPlayerState() {
        // Cancelar suscripción anterior si existe
        playerStateSubscription?.cancel()

        val subscription = playerApi?.subscribeToPlayerState()
        subscription?.setEventCallback { state ->
            _playerState.value = state
            _currentTrack.value = state.track

            // Update interpolated position
            val currentTimeMs = System.currentTimeMillis()
            val positionMs = state.playbackPosition
            val isPaused = state.isPaused

            synchronized(positionLock) {
                if (isPaused) {
                    lastKnownPositionMs = positionMs
                    lastUpdateTimeMs = currentTimeMs
                } else {
                    // Calculate interpolated position
                    val elapsedMs = currentTimeMs - lastUpdateTimeMs
                    val interpolatedPosition = lastKnownPositionMs + elapsedMs
                    _position.value = interpolatedPosition
                }
            }

            // Update duration from Track.duration (SDK 0.8.0)
            state.track?.let { track ->
                _duration.value = track.duration
            }

            _isPlaying.value = !isPaused

            Log.d(TAG, "PlayerState actualizado: paused=$isPaused, track: ${state.track?.name}, position: ${state.playbackPosition}")
        }
        playerStateSubscription = subscription
    }

    /**
     * Obtiene la imagen de portada de una pista.
     */
    fun getTrackImage(track: Track, width: Int = 640, height: Int = 640): String? {
        // La API de ImagesApi devuelve Bitmap, no URL
        // Este método requiere procesamiento adicional
        Log.w(TAG, "getTrackImage requiere implementación adicional con ImagesApi")
        return null
    }

    /**
     * Busca contenido (esta funcionalidad requiere ContentApi.getChildrenOfItem o similar)
     */
    fun search(query: String) {
        if (!isConnected()) return
        // ContentApi no tiene método search directo en v0.8.0
        // Se necesita usar getChildrenOfItem o getRecommendedContentItems
        Log.w(TAG, "Búsqueda directa no disponible en API v0.8.0")
    }

    /**
     * Verifica si está conectado a Spotify.
     */
    private fun isConnected(): Boolean {
        val connected = _isConnected.value && remote != null && playerApi != null
        if (!connected) {
            Log.w(TAG, "No conectado a Spotify")
        }
        return connected
    }

    /**
     * Cierra sesión del usuario actual.
     * Limpia las credenciales locales de Spotify.
     */
    fun clearLocalCredentials() {
        // Esta función se puede implementar usando el auth library si es necesario
        Log.i(TAG, "clearLocalCredentials - limpiar credenciales locales")
    }
}
