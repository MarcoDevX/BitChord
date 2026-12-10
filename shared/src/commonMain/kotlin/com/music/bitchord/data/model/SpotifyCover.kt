package com.music.bitchord.data.model

/**
 * Representa una portada de Spotify de forma multiplataforma,
 * sin dependencias de Android o SDK de Spotify.
 */
data class SpotifyCover(
    val data: ByteArray,
    val mimeType: String = "image/jpeg"
)

/**
 * Estado de carga de portada Spotify.
 */
sealed interface SpotifyCoverState {
    data class Loading(val spotifyUri: String) : SpotifyCoverState
    data class Loaded(val cover: SpotifyCover) : SpotifyCoverState
    data class Error(val spotifyUri: String, val throwable: Throwable) : SpotifyCoverState
    object Empty : SpotifyCoverState
}

/**
 * Interfaz para cargar portadas de Spotify.
 */
interface SpotifyCoverLoader {
    /**
     * Carga la portada de forma asíncrona para una URI dada.
     */
    suspend fun loadCover(spotifyUri: String): SpotifyCover?
}
