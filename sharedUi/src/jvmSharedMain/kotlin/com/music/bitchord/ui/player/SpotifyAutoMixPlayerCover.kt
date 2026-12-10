package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.music.bitchord.data.model.SpotifyCoverLoader
import com.music.bitchord.data.model.SpotifyCoverState
import com.music.bitchord.playback.AutoMixCoverFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayInputStream

@Composable
internal fun SpotifyAutoMixPlayerCover(
    spotifyUri: String,
    coverLoader: SpotifyCoverLoader,
    frames: AutoMixCoverFrames?,
    modifier: Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stateFlow = remember(spotifyUri, coverLoader) {
        val state = MutableStateFlow<SpotifyCoverState>(SpotifyCoverState.Loading(spotifyUri))
        scope.launch {
            try {
                val cover = coverLoader.loadCover(spotifyUri)
                if (cover != null) {
                    state.value = SpotifyCoverState.Loaded(cover)
                } else {
                    state.value = SpotifyCoverState.Empty
                }
            } catch (e: Exception) {
                state.value = SpotifyCoverState.Error(spotifyUri, e)
            }
        }
        state
    }

    val coverState by stateFlow.collectAsState()

    AutoMixCover(frames, modifier, blur = true) { artworkModifier ->
        when (val state = coverState) {
            is SpotifyCoverState.Loaded -> {
                val imageRequest = remember(state.cover.data) {
                    ImageRequest.Builder(context)
                        .data(ByteArrayInputStream(state.cover.data))
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = artworkModifier
                )
            }
            is SpotifyCoverState.Loading -> {
                Box(
                    modifier = artworkModifier.background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        strokeWidth = 1.5.dp
                    )
                }
            }
            else -> {
                Box(
                    modifier = artworkModifier.background(MaterialTheme.colorScheme.surfaceVariant)
                )
            }
        }
    }
}
