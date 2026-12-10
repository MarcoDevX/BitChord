package com.music.bitchord.auth.spotify

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.toSong
import com.spotify.protocol.types.Album
import com.spotify.protocol.types.Artist
import com.spotify.protocol.types.ImageUri
import com.spotify.protocol.types.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tests for Track.toSong() extension function.
 *
 * Verifies that Spotify SDK Track objects are correctly converted to BitChord Song objects,
 * including: videoId derivation from URI, duration formatting, and thumbnail extraction.
 */
class SpotifyTrackToSongTest {

    /**
     * Helper to create a mock Track with specified fields.
     * Uses Spotify SDK Track constructor: (artist, artists, album, duration, name, uri, imageUri, isEpisode, isPodcast)
     */
    private fun createTrack(
        uri: String = "spotify:track:test123",
        name: String = "Test Song",
        duration: Long = 210000L, // 3:30
        artists: List<Artist>? = listOf(createArtist("Test Artist")),
        album: Album? = createAlbum("Test Album"),
        imageUri: ImageUri? = createImageUri("https://i.scdn.co/image/abc123")
    ): Track {
        val artistField = artists?.firstOrNull()
        return Track(
            artistField,           // deprecated artist field
            artists,               // artists list
            album,
            duration,
            name,
            uri,
            imageUri,
            isEpisode = false,
            isPodcast = false
        )
    }

    private fun createArtist(name: String): Artist {
        return Artist("", "spotify:artist:artist_$name") // uri is the second parameter
    }

    private fun createAlbum(name: String): Album {
        return Album("", "spotify:album:album_$name") // uri is the second parameter
    }

    private fun createImageUri(url: String): ImageUri {
        return ImageUri(url)
    }

    @Test
    fun `toSong derives videoId from uri not id`() {
        val track = createTrack(uri = "spotify:track:abc123xyz")
        val song = track.toSong()
        // Should derive videoId from uri, NOT from non-existent id field
        assertEquals("sp:abc123xyz", song.videoId)
    }

    @Test
    fun `toSong preserves duration in M:SS format`() {
        val track = createTrack(duration = 210000L) // 3:30
        val song = track.toSong()
        assertEquals("3:30", song.durationText)
    }

    @Test
    fun `toSong formats duration for short tracks`() {
        val track = createTrack(duration = 120000L) // 2:00
        val song = track.toSong()
        assertEquals("2:00", song.durationText)
    }

    @Test
    fun `toSong formats duration for very long tracks`() {
        val track = createTrack(duration = 375000L) // 6:15
        val song = track.toSong()
        assertEquals("6:15", song.durationText)
    }

    @Test
    fun `toSong extracts thumbnail from imageUri when raw is valid URL`() {
        // NOTE: In real Spotify SDK usage, ImageUri.raw is NOT a valid HTTP URL.
        // It's an internal Spotify identifier (toString() returns "ImageId{...}").
        // This test validates the contract: if imageUri.raw happens to be a valid HTTP URL,
        // it is used as thumbnailUrl. Otherwise, thumbnailUrl is null.
        val track = createTrack(imageUri = createImageUri("https://i.scdn.co/image/abc123"))
        val song = track.toSong()
        assertEquals("https://i.scdn.co/image/abc123", song.thumbnailUrl)
    }

    @Test
    fun `toSong sets thumbnail to null when imageUri raw is not valid URL`() {
        // Real Spotify ImageUri.raw is an internal identifier, not a valid HTTPS URL
        // e.g., toString() returns "ImageId{abc123}" not a URL
        val track = createTrack(imageUri = createImageUri("ImageId{abc123}"))
        val song = track.toSong()
        assertNull("imageUri.raw that doesn't start with 'http' should result in null thumbnailUrl", song.thumbnailUrl)
    }

    @Test
    fun `toSong extracts artist from artists list`() {
        val track = createTrack(
            artists = listOf(createArtist("Artist One"), createArtist("Artist Two"))
        )
        val song = track.toSong()
        assertEquals("Artist One", song.artist)
        assertEquals(2, song.artists.size)
        assertEquals("Artist One", song.artists[0].name)
        assertEquals("Artist Two", song.artists[1].name)
    }

    @Test
    fun `toSong extracts album name`() {
        val track = createTrack()
        val song = track.toSong()
        assertEquals("Test Album", song.albumName)
    }

    @Test
    fun `toSong preserves title from track`() {
        val track = createTrack(name = "My Awesome Song")
        val song = track.toSong()
        assertEquals("My Awesome Song", song.title)
    }

    @Test
    fun `toSong handles null imageUri gracefully`() {
        val track = createTrack(imageUri = null)
        val song = track.toSong()
        assertEquals(null, song.thumbnailUrl)
    }

    @Test
    fun `toSong handles null artists gracefully`() {
        val track = createTrack(artists = null)
        val song = track.toSong()
        // Should still have empty artists list and empty primary artist
        assertEquals("", song.artist)
    }

    @Test
    fun `toSong handles zero duration`() {
        val track = createTrack(duration = 0L)
        val song = track.toSong()
        assertEquals("", song.durationText)
    }

    @Test
    fun `toSong handles near-zero duration 59 seconds`() {
        val track = createTrack(duration = 59000L) // 59 seconds -> 0:59
        val song = track.toSong()
        assertEquals("0:59", song.durationText)
    }

    @Test
    fun `toSong handles one-minute duration`() {
        val track = createTrack(duration = 60000L) // 60 seconds = 1 minute -> 1:00
        val song = track.toSong()
        assertEquals("1:00", song.durationText)
    }

    @Test
    fun `toSong handles multi-minute duration`() {
        val track = createTrack(duration = 630000L) // 630 seconds = 10:30
        val song = track.toSong()
        assertEquals("10:30", song.durationText)
    }

    @Test
    fun `toSong handles very long duration`() {
        val track = createTrack(duration = 7260000L) // 2 hours 1 minute -> 121:00
        val song = track.toSong()
        assertEquals("121:00", song.durationText)
    }

    @Test
    fun `toSong handles negative duration`() {
        val track = createTrack(duration = -1L)
        val song = track.toSong()
        assertEquals("", song.durationText)
    }

    @Test
    fun `toSong derives videoId from uri with different format`() {
        val track = createTrack(uri = "spotify:track:4uLU6hMCjMI75M1A2tKUQX")
        val song = track.toSong()
        assertEquals("sp:4uLU6hMCjMI75M1A2tKUQX", song.videoId)
    }

    @Test
    fun `toSong preserves context uri`() {
        val track = createTrack()
        val song = track.toSong(contextUri = "spotify:playlist:testPlaylist")
        assertEquals("spotify:playlist:testPlaylist", song.spotifyContextUri)
    }

    @Test
    fun `toSong preserves context index`() {
        val track = createTrack()
        val song = track.toSong(contextIndex = 5)
        assertEquals(5, song.spotifyContextIndex)
    }

    @Test
    fun `toSong sets spotifyUri from track uri`() {
        val track = createTrack(uri = "spotify:track:spotifyTrack123")
        val song = track.toSong()
        assertEquals("spotify:track:spotifyTrack123", song.spotifyUri)
    }

    @Test
    fun `toSong identifies as Spotify track`() {
        val track = createTrack()
        val song = track.toSong()
        assertEquals(true, song.isSpotifyTrack)
    }
}