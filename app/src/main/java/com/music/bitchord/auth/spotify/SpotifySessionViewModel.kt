/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * BitChord - Spotify Session ViewModel
 *
 * ViewModel que administra el ciclo de vida del SpotifyRemoteController
 * a nivel de sesión, independiente de la pantalla de debug.
 */
package com.music.bitchord.auth.spotify

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.music.bitchord.BuildConfig

/**
 * Estado de la sesión de Spotify.
 */
enum class SpotifySessionState {
    /** No hay conexión establecida */
    DISCONNECTED,
    /** Conectando a Spotify */
    CONNECTING,
    /** Conectado y listo para reproducir */
    CONNECTED,
    /** Error de conexión */
    ERROR
}

/**
 * ViewModel que administra el SpotifyRemoteController a nivel de sesión.
 *
 * Este ViewModel persiste independientemente de la navegación entre pantallas,
 * permitiendo que la conexión a Spotify se mantenga activa incluso cuando
 * se abandona la pantalla de debug.
 *
 * Uso:
 * ```kotlin
 * val viewModel: SpotifySessionViewModel = viewModel()
 * val controller = viewModel.controller
 * ```
 */
class SpotifySessionViewModel(
    application: Application,
    private val clientId: String = BuildConfig.SPOTIFY_CLIENT_ID,
    private val redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "SpotifySessionViewModel"

        fun create(
            application: Application,
            clientId: String = BuildConfig.SPOTIFY_CLIENT_ID,
            redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
        ): SpotifySessionViewModel {
            return SpotifySessionViewModel(application, clientId, redirectUri)
        }
    }

    // Singleton controller instance - shared across the session
    private var _controller: SpotifyRemoteController? = null

    /**
     * El controlador Spotify, creado bajo petición.
     * El usuario debe llamar a connect() cuando sea apropiado.
     */
    val controller: SpotifyRemoteController
        get() {
            if (_controller == null) {
                _controller = SpotifyRemoteController(
                    context = getApplication(),
                    clientId = clientId,
                    redirectUri = redirectUri
                )
            }
            return _controller!!
        }

    private var _sessionState = MutableStateFlow(SpotifySessionState.DISCONNECTED)
    val sessionState: StateFlow<SpotifySessionState> = _sessionState

    private var _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    /**
     * Conecta al controlador Spotify.
     * La conexión persiste mientras el ViewModel exista.
     */
    fun connect(lifecycleOwner: LifecycleOwner) {
        // Validate configuration first
        if (clientId.isBlank()) {
            _errorMessage.value = "Spotify Client ID no configurado"
            Log.e(TAG, "Client ID no configurado")
            return
        }
        if (redirectUri.isBlank()) {
            _errorMessage.value = "Spotify Redirect URI no configurado"
            Log.e(TAG, "Redirect URI no configurado")
            return
        }

        _sessionState.value = SpotifySessionState.CONNECTING
        _errorMessage.value = null

        viewModelScope.launch {
            try {
                controller.connect(lifecycleOwner)

                // Wait for connection to complete (success or failure)
                // The controller's connect() method will update the state via callbacks
                // We'll observe the state externally via sessionState flow
            } catch (e: Exception) {
                _sessionState.value = SpotifySessionState.ERROR
                _errorMessage.value = e.message
                Log.e(TAG, "Error al conectar: ${e.message}")
            }
        }
    }

    /**
     * Desconecta del controlador Spotify.
     */
    fun disconnect() {
        viewModelScope.launch {
            controller.disconnect()
            _sessionState.value = SpotifySessionState.DISCONNECTED
        }
    }

    /**
     * Reinicia la conexión (desconecta y vuelve a conectar).
     */
    fun reconnect(lifecycleOwner: LifecycleOwner) {
        viewModelScope.launch {
            disconnect()
            connect(lifecycleOwner)
        }
    }

    override fun onCleared() {
        super.onCleared()
        // Clean up controller when ViewModel is destroyed
        _controller?.disconnect()
        _controller = null
        Log.d(TAG, "ViewModel cleared, controller disconnected")
    }
}

/**
 * Factory para crear SpotifySessionViewModel con dependencias personalizadas.
 */
class SpotifySessionViewModelFactory(
    private val application: Application,
    private val clientId: String = BuildConfig.SPOTIFY_CLIENT_ID,
    private val redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SpotifySessionViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return SpotifySessionViewModel(application, clientId, redirectUri) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

/**
 * Factory alternativa que acepta Context en lugar de Application.
 * Útil cuando se crea desde un composable con LocalContext.current.
 */
class SpotifySessionViewModelContextFactory(
    private val context: android.content.Context,
    private val clientId: String = BuildConfig.SPOTIFY_CLIENT_ID,
    private val redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SpotifySessionViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            // Cast to Application - Context is always an Application in Activity context
            val application = context.applicationContext as? Application
                ?: throw IllegalArgumentException("Context is not an Application context")
            return SpotifySessionViewModel(application, clientId, redirectUri) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
