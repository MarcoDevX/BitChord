/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Internal playback ports used by PlaybackCoordinator.
 * The adapters keep Media3 and Spotify SDK types at the integration boundary,
 * allowing coordinator tests to use deterministic fakes without subclassing
 * MediaController or constructing a real Spotify App Remote connection.
 */
package com.music.bitchord.playback

import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.music.bitchord.auth.spotify.SpotifyRemoteController
import com.music.bitchord.data.model.Song
import com.spotify.protocol.types.Track
import kotlinx.coroutines.flow.StateFlow

/** Minimal Media3 surface consumed by [PlaybackCoordinator]. */
internal interface PlaybackMediaController {
    val currentMediaItem: MediaItem?
    val duration: Long
    val isPlaying: Boolean
    val currentPosition: Long
    val maxSeekToPreviousPosition: Long
    val currentMediaItemIndex: Int
    val mediaItemCount: Int

    fun hasPreviousMediaItem(): Boolean
    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun seekToNextMediaItem()
    fun seekToPreviousMediaItem()
    fun addMediaItems(index: Int, mediaItems: List<MediaItem>)
    fun removeMediaItems(fromIndex: Int, toIndex: Int)

    suspend fun playSongs(songs: List<Song>, startIndex: Int)
    suspend fun playBoundedContext(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?,
        shuffle: Boolean,
    )
    suspend fun beginRadioQueue()
    suspend fun commitRadioQueue()

    interface Listener {
        fun onMediaItemTransition(mediaItem: MediaItem?)
        fun onIsPlayingChanged(isPlaying: Boolean)
        fun onPlaybackStateChanged(playbackState: Int)
        fun onEvents()
    }
}

/** Minimal Spotify App Remote surface consumed by [PlaybackCoordinator]. */
internal interface SpotifyPlaybackController {
    val isConnected: StateFlow<Boolean>
    val isConnecting: StateFlow<Boolean>
    val errorMessage: StateFlow<String?>
    val currentTrack: StateFlow<Track?>
    val currentContextUri: StateFlow<String?>
    val isPlaying: StateFlow<Boolean>
    val duration: StateFlow<Long>
    val position: StateFlow<Long>

    fun connect(lifecycleOwner: LifecycleOwner)
    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun skipToNext()
    fun skipToPrevious()
    fun playFromContext(contextUri: String, index: Int)
    fun playTrack(trackUri: String)
}

/** Bridges the app's Media3 controller to the coordinator's narrow interface. */
internal class Media3PlaybackControllerAdapter(
    private val controller: MediaController,
) : PlaybackMediaController {
    private val listenerBridges = mutableMapOf<PlaybackMediaController.Listener, Player.Listener>()

    override val currentMediaItem: MediaItem?
        get() = controller.currentMediaItem
    override val duration: Long
        get() = controller.duration
    override val isPlaying: Boolean
        get() = controller.isPlaying
    override val currentPosition: Long
        get() = controller.currentPosition
    override val maxSeekToPreviousPosition: Long
        get() = controller.maxSeekToPreviousPosition
    override val currentMediaItemIndex: Int
        get() = controller.currentMediaItemIndex
    override val mediaItemCount: Int
        get() = controller.mediaItemCount

    override fun hasPreviousMediaItem(): Boolean = controller.hasPreviousMediaItem()

    override fun addListener(listener: PlaybackMediaController.Listener) {
        if (listenerBridges.containsKey(listener)) return

        val bridge = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener.onMediaItemTransition(mediaItem)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener.onIsPlayingChanged(isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                listener.onPlaybackStateChanged(playbackState)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                listener.onEvents()
            }
        }

        listenerBridges[listener] = bridge
        controller.addListener(bridge)
    }

    override fun removeListener(listener: PlaybackMediaController.Listener) {
        listenerBridges.remove(listener)?.let(controller::removeListener)
    }

    override fun play() = controller.play()
    override fun pause() = controller.pause()
    override fun seekTo(positionMs: Long) = controller.seekTo(positionMs)
    override fun seekToNextMediaItem() = controller.seekToNextMediaItem()
    override fun seekToPreviousMediaItem() = controller.seekToPreviousMediaItem()
    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) =
        controller.addMediaItems(index, mediaItems)
    override fun removeMediaItems(fromIndex: Int, toIndex: Int) =
        controller.removeMediaItems(fromIndex, toIndex)

    override suspend fun playSongs(songs: List<Song>, startIndex: Int) {
        controller.playSongs(songs, startIndex)
    }

    override suspend fun playBoundedContext(
        songs: List<Song>,
        startIndex: Int,
        source: QueueSource,
        continuationToken: String?,
        shuffle: Boolean,
    ) {
        controller.playBoundedContext(songs, startIndex, source, continuationToken, shuffle)
    }

    override suspend fun beginRadioQueue() = controller.beginRadioQueue()
    override suspend fun commitRadioQueue() = controller.commitRadioQueue()
}

/** Delegates the Spotify port to the existing production App Remote controller. */
internal class SpotifyRemoteControllerAdapter(
    private val controller: SpotifyRemoteController,
) : SpotifyPlaybackController {
    override val isConnected: StateFlow<Boolean>
        get() = controller.isConnected
    override val isConnecting: StateFlow<Boolean>
        get() = controller.isConnecting
    override val errorMessage: StateFlow<String?>
        get() = controller.errorMessage
    override val currentTrack: StateFlow<Track?>
        get() = controller.currentTrack
    override val currentContextUri: StateFlow<String?>
        get() = controller.currentContextUri
    override val isPlaying: StateFlow<Boolean>
        get() = controller.isPlaying
    override val duration: StateFlow<Long>
        get() = controller.duration
    override val position: StateFlow<Long>
        get() = controller.position

    override fun connect(lifecycleOwner: LifecycleOwner) = controller.connect(lifecycleOwner)
    override fun play() = controller.play()
    override fun pause() = controller.pause()
    override fun togglePlayPause() = controller.togglePlayPause()
    override fun seekTo(positionMs: Long) = controller.seekTo(positionMs)
    override fun skipToNext() = controller.skipToNext()
    override fun skipToPrevious() = controller.skipToPrevious()
    override fun playFromContext(contextUri: String, index: Int) =
        controller.playFromContext(contextUri, index)
    override fun playTrack(trackUri: String) = controller.playTrack(trackUri)
}
