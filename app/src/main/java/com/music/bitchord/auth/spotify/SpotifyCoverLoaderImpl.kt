package com.music.bitchord.auth.spotify

import com.music.bitchord.data.model.SpotifyCover
import com.music.bitchord.data.model.SpotifyCoverLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import android.graphics.Bitmap
import kotlinx.coroutines.withContext

/**
 * Implementación Android de [SpotifyCoverLoader] que usa [SpotifyRemoteController]
 * y la ImagesApi del SDK de Spotify App Remote.
 */
class SpotifyCoverLoaderImpl(
    private val spotifyController: SpotifyRemoteController,
    private val scope: CoroutineScope
) : SpotifyCoverLoader {

    override suspend fun loadCover(spotifyUri: String): SpotifyCover? {
        // Extract track ID from Spotify URI (e.g., "spotify:track:abc123" -> "abc123")
        val trackId = spotifyUri.removePrefix("spotify:track:")
        if (trackId == spotifyUri || trackId.isBlank()) {
            return null
        }

        // Try to get the current track from the controller
        val currentTrack = spotifyController.currentTrack.value
        if (currentTrack == null) {
            return null
        }

        // Verify this is the track we're looking for
        if (currentTrack.uri != spotifyUri) {
            // Track doesn't match - we can't load cover for arbitrary tracks
            // without being in the player context
            return null
        }

        val imageUri = currentTrack.imageUri ?: return null

        // Load image using existing cached logic
        val bitmap = spotifyController.getTrackImage(imageUri) ?: return null

        // Convert Bitmap to ByteArray off the main thread
        return withContext(kotlinx.coroutines.Dispatchers.IO) {
            bitmap.compressToByteArray()
        }
    }

    private fun Bitmap.compressToByteArray(): SpotifyCover {
        val byteArray = java.io.ByteArrayOutputStream().apply {
            compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, this)
        }.toByteArray()
        return SpotifyCover(byteArray, "image/jpeg")
    }
}
