package com.custom.carlauncher

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

data class MusicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val folder: String,
    val uri: String,
    val artworkUri: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val source: String = "internal",
    val mimeType: String = ""
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("folder", folder)
        put("uri", uri)
        put("artworkUri", artworkUri)
        put("durationMs", durationMs)
        put("sizeBytes", sizeBytes)
        put("source", source)
        put("mimeType", mimeType)
    }

    fun toMediaItem(): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_TRACK_ID, id)
            putString(EXTRA_SOURCE, source)
            putString(EXTRA_FOLDER, folder)
            putString(EXTRA_ALBUM, album)
            putString(EXTRA_ARTWORK_URI, artworkUri)
            putLong(EXTRA_DURATION_MS, durationMs)
        }
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setExtras(extras)

        if (artworkUri.isNotBlank()) {
            try {
                metaBuilder.setArtworkUri(Uri.parse(artworkUri))
            } catch (_: Exception) {
            }
        }

        val itemBuilder = MediaItem.Builder()
            .setMediaId(id)
            .setUri(Uri.parse(uri))
            .setMediaMetadata(metaBuilder.build())

        if (mimeType.isNotBlank()) {
            itemBuilder.setMimeType(mimeType)
        }
        return itemBuilder.build()
    }

    companion object {
        const val EXTRA_TRACK_ID = "obsidian_track_id"
        const val EXTRA_SOURCE = "obsidian_source"
        const val EXTRA_FOLDER = "obsidian_folder"
        const val EXTRA_ALBUM = "obsidian_album"
        const val EXTRA_ARTWORK_URI = "obsidian_artwork_uri"
        const val EXTRA_DURATION_MS = "obsidian_duration_ms"

        fun toJsonArray(tracks: List<MusicTrack>): String {
            val arr = JSONArray()
            for (t in tracks) {
                arr.put(t.toJsonObject())
            }
            return arr.toString()
        }

        fun fromMediaItem(item: MediaItem): MusicTrack {
            val meta = item.mediaMetadata
            val extras = meta.extras
            val uriStr = item.localConfiguration?.uri?.toString().orEmpty()
            return MusicTrack(
                id = extras?.getString(EXTRA_TRACK_ID) ?: item.mediaId,
                title = meta.title?.toString().orEmpty().ifBlank { "Unknown Title" },
                artist = meta.artist?.toString().orEmpty().ifBlank { "Unknown Artist" },
                album = extras?.getString(EXTRA_ALBUM)
                    ?: meta.albumTitle?.toString().orEmpty(),
                folder = extras?.getString(EXTRA_FOLDER).orEmpty(),
                uri = uriStr,
                artworkUri = extras?.getString(EXTRA_ARTWORK_URI)
                    ?: meta.artworkUri?.toString().orEmpty(),
                durationMs = extras?.getLong(EXTRA_DURATION_MS, 0L) ?: 0L,
                source = extras?.getString(EXTRA_SOURCE) ?: "internal"
            )
        }
    }
}
