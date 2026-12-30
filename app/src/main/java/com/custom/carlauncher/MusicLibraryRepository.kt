package com.custom.carlauncher

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import android.util.LruCache
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

object MusicLibraryRepository {

    val SUPPORTED_EXTS = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus")
    private const val MAX_TRACKS = 2000
    private const val MAX_TAG_PROBES_PER_SCAN = 120

    private val artCache = LruCache<String, String>(24)

    private fun mimeForExt(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        else -> ""
    }

    fun scanAllAudio(
        context: Context,
        savedFolderUris: Set<String>,
        pickedTracks: List<MusicTrack>
    ): List<MusicTrack> {
        val result = ArrayList<MusicTrack>()
        val seenKeys = HashSet<String>()
        var tagProbesUsed = 0

        // Tier 1: Android MediaStore (all external volumes on API 29+ including indexed USB/OTG)
        queryMediaStore(context, result, seenKeys)

        // Tier 2: Dynamic StorageManager volumes & common head-unit USB/OTG mount paths
        val roots = discoverStorageRoots(context)
        for ((dir, src) in roots) {
            tagProbesUsed = walkDirectory(
                dir = dir,
                source = src,
                depth = 0,
                maxDepth = 5,
                out = result,
                seenKeys = seenKeys,
                tagProbesUsed = tagProbesUsed
            )
        }

        // Tier 3: Persisted Android Storage Access Framework (SAF) folder trees
        for (treeStr in savedFolderUris) {
            try {
                val treeUri = Uri.parse(treeStr)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                tagProbesUsed = walkSafTree(
                    context = context,
                    treeUri = treeUri,
                    documentId = rootDocId,
                    folderLabel = extractFolderLabel(treeUri),
                    depth = 0,
                    maxDepth = 5,
                    out = result,
                    seenKeys = seenKeys,
                    tagProbesUsed = tagProbesUsed
                )
            } catch (_: Exception) {
            }
        }

        // Tier 4: Persisted individually picked audio files
        for (p in pickedTracks) {
            if (!isUriAccessible(context, p.uri)) continue
            if (seenKeys.add("picked_${p.uri}")) {
                result.add(p)
            }
        }

        return result.sortedWith(
            compareBy({ sourceRank(it.source) }, { it.title.lowercase(Locale.ROOT) })
        )
    }

    private fun sourceRank(source: String): Int = when (source) {
        "usb" -> 0
        "folder" -> 1
        "picked" -> 2
        else -> 3
    }

    private fun queryMediaStore(
        context: Context,
        out: MutableList<MusicTrack>,
        seenKeys: MutableSet<String>
    ) {
        val resolver = context.contentResolver
        val volumes: List<Pair<Uri, String>> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val list = ArrayList<Pair<Uri, String>>()
            try {
                val names = MediaStore.getExternalVolumeNames(context)
                for (name in names) {
                    val src = if (name == MediaStore.VOLUME_EXTERNAL_PRIMARY) "internal" else "usb"
                    list.add(Pair(MediaStore.Audio.Media.getContentUri(name), src))
                }
            } catch (_: Exception) {
            }
            if (list.isEmpty()) list.add(Pair(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "internal"))
            list
        } else {
            listOf(Pair(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "internal"))
        }

        val projList = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projList.add(MediaStore.Audio.Media.RELATIVE_PATH)
        }
        val projection = projList.toTypedArray()
        val albumArtBase = Uri.parse("content://media/external/audio/albumart")

        for ((tableUri, defaultSrc) in volumes) {
            try {
                val cursor = resolver.query(
                    tableUri,
                    projection,
                    "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DURATION} >= 15000",
                    null,
                    "${MediaStore.Audio.Media.TITLE} ASC"
                )
                if (cursor != null) {
                    cursor.use { c ->
                        val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                        val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                        val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                        val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                        val albumIdIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                        val durIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                        val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                        val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                        val mimeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                        val dataIdx = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                        val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                        } else {
                            -1
                        }

                        while (c.moveToNext() && out.size < MAX_TRACKS) {
                            val rowId = if (idIdx >= 0) c.getLong(idIdx) else continue
                            val dispName = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else ""
                            val ext = dispName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                            val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                            if (ext.isNotEmpty() && ext !in SUPPORTED_EXTS && !mime.startsWith("audio/")) {
                                continue
                            }

                            val rawTitle = if (titleIdx >= 0) c.getString(titleIdx).orEmpty() else ""
                            val artist = if (artistIdx >= 0) c.getString(artistIdx).orEmpty() else ""
                            val album = if (albumIdx >= 0) c.getString(albumIdx).orEmpty() else ""
                            val albumId = if (albumIdIdx >= 0) c.getLong(albumIdIdx) else -1L
                            val dur = if (durIdx >= 0) c.getLong(durIdx) else 0L
                            val size = if (sizeIdx >= 0) c.getLong(sizeIdx) else 0L
                            val dataPath = if (dataIdx >= 0) c.getString(dataIdx).orEmpty() else ""
                            val relPath = if (relIdx >= 0) c.getString(relIdx).orEmpty() else ""

                            val src = if (looksLikeUsbPath(dataPath)) "usb" else defaultSrc
                            val dedupKey = when {
                                dataPath.isNotBlank() -> dataPath.lowercase(Locale.ROOT)
                                dispName.isNotBlank() -> "${dispName.lowercase(Locale.ROOT)}|$size"
                                else -> "ms_$rowId"
                            }
                            if (!seenKeys.add(dedupKey)) continue

                            val folderName = when {
                                relPath.isNotBlank() -> relPath.trimEnd('/').substringAfterLast('/', "Storage")
                                dataPath.isNotBlank() -> File(dataPath).parentFile?.name ?: "Storage"
                                else -> if (src == "usb") "USB" else "Internal"
                            }
                            val contentUri = ContentUris.withAppendedId(tableUri, rowId).toString()
                            val artUri = if (albumId > 0L && defaultSrc == "internal") {
                                ContentUris.withAppendedId(albumArtBase, albumId).toString()
                            } else {
                                ""
                            }

                            out.add(
                                MusicTrack(
                                    id = "ms_${defaultSrc}_$rowId",
                                    title = rawTitle.ifBlank {
                                        dispName.substringBeforeLast('.').ifBlank { "Audio Track" }
                                    },
                                    artist = if (artist.isBlank() || artist == "<unknown>") {
                                        if (src == "usb") "USB Audio" else "Unknown Artist"
                                    } else {
                                        artist
                                    },
                                    album = if (album.isBlank() || album == "<unknown>") folderName else album,
                                    folder = folderName,
                                    uri = contentUri,
                                    artworkUri = artUri,
                                    durationMs = dur,
                                    sizeBytes = size,
                                    source = src,
                                    mimeType = mime.ifBlank { mimeForExt(ext) }
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun discoverStorageRoots(context: Context): List<Pair<File, String>> {
        val seenPaths = HashSet<String>()
        val roots = ArrayList<Pair<File, String>>()

        fun addIfReadable(dir: File?, source: String) {
            if (dir == null) return
            val path = try {
                dir.canonicalPath
            } catch (_: Exception) {
                dir.absolutePath
            }
            if (path.isBlank() || path == "/storage/emulated" || path == "/storage/self") return
            if (!seenPaths.add(path)) return
            if (dir.exists() && dir.isDirectory && dir.canRead()) {
                roots.add(Pair(dir, source))
            }
        }

        try {
            addIfReadable(Environment.getExternalStorageDirectory(), "internal")
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                val vols = sm?.storageVolumes
                if (vols != null) {
                    for (vol in vols) {
                        val src = if (vol.isPrimary) "internal" else "usb"
                        val dir: File? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            vol.directory
                        } else {
                            try {
                                val method = vol.javaClass.getMethod("getPath")
                                val p = method.invoke(vol) as? String
                                if (!p.isNullOrBlank()) File(p) else null
                            } catch (_: Exception) {
                                null
                            }
                        }
                        addIfReadable(dir, src)
                    }
                }
            } catch (_: Exception) {
            }
        }

        val mountParents = listOf(
            "/storage",
            "/mnt/media_rw",
            "/mnt/usb_storage",
            "/mnt/usbhost",
            "/mnt/udisk",
            "/mnt/usbdisk",
            "/mnt/extsd",
            "/mnt/external_sd"
        )
        for (parentPath in mountParents) {
            val parent = File(parentPath)
            if (parent.exists() && parent.isDirectory && parent.canRead()) {
                val children = parent.listFiles()
                if (children != null) {
                    for (child in children) {
                        val low = child.name.lowercase(Locale.ROOT)
                        if (low == "emulated" || low == "self") continue
                        if (child.isDirectory) addIfReadable(child, "usb")
                    }
                }
                if (parentPath != "/storage" && parentPath != "/mnt/media_rw") {
                    addIfReadable(parent, "usb")
                }
            }
        }
        return roots
    }

    private fun looksLikeUsbPath(path: String): Boolean {
        if (path.isBlank()) return false
        val low = path.lowercase(Locale.ROOT)
        if (low.contains("/storage/emulated/0") || low.startsWith("/sdcard")) return false
        return low.contains("usb") ||
            low.contains("udisk") ||
            low.contains("extsd") ||
            low.contains("external_sd") ||
            low.contains("/mnt/media_rw/") ||
            (low.startsWith("/storage/") && !low.startsWith("/storage/emulated"))
    }

    private fun walkDirectory(
        dir: File,
        source: String,
        depth: Int,
        maxDepth: Int,
        out: MutableList<MusicTrack>,
        seenKeys: MutableSet<String>,
        tagProbesUsed: Int
    ): Int {
        if (depth > maxDepth || out.size >= MAX_TRACKS) return tagProbesUsed
        val lowName = dir.name.lowercase(Locale.ROOT)
        if (depth > 0 && (lowName.startsWith(".") || lowName == "android")) return tagProbesUsed

        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return tagProbesUsed

        var probes = tagProbesUsed
        for (f in children) {
            if (out.size >= MAX_TRACKS) return probes
            if (f.isDirectory) {
                probes = walkDirectory(f, source, depth + 1, maxDepth, out, seenKeys, probes)
            } else if (f.isFile) {
                val ext = f.extension.lowercase(Locale.ROOT)
                if (ext !in SUPPORTED_EXTS) continue
                if (source == "internal" && f.length() < 80_000L) continue

                val key = try {
                    f.canonicalPath.lowercase(Locale.ROOT)
                } catch (_: Exception) {
                    f.absolutePath.lowercase(Locale.ROOT)
                }
                if (!seenKeys.add(key)) continue

                var title = f.nameWithoutExtension
                var artist = if (source == "usb") "USB / ${dir.name}" else "Unknown Artist"
                var album = dir.name
                var dur = 0L

                if (probes < MAX_TAG_PROBES_PER_SCAN) {
                    probes++
                    val tags = readBasicTagsFromFile(f.absolutePath)
                    if (tags.title.isNotBlank()) title = tags.title
                    if (tags.artist.isNotBlank()) artist = tags.artist
                    if (tags.album.isNotBlank()) album = tags.album
                    if (tags.durationMs > 0L) dur = tags.durationMs
                }

                out.add(
                    MusicTrack(
                        id = "fs_${source}_${key.hashCode()}",
                        title = title,
                        artist = artist,
                        album = album,
                        folder = dir.name,
                        uri = Uri.fromFile(f).toString(),
                        artworkUri = "",
                        durationMs = dur,
                        sizeBytes = f.length(),
                        source = source,
                        mimeType = mimeForExt(ext)
                    )
                )
            }
        }
        return probes
    }

    private fun walkSafTree(
        context: Context,
        treeUri: Uri,
        documentId: String,
        folderLabel: String,
        depth: Int,
        maxDepth: Int,
        out: MutableList<MusicTrack>,
        seenKeys: MutableSet<String>,
        tagProbesUsed: Int
    ): Int {
        if (depth > maxDepth || out.size >= MAX_TRACKS) return tagProbesUsed
        var probes = tagProbesUsed
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        try {
            val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            if (cursor != null) {
                cursor.use { c ->
                    while (c.moveToNext() && out.size < MAX_TRACKS) {
                        val docId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        val size = if (!c.isNull(3)) c.getLong(3) else 0L

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            probes = walkSafTree(
                                context = context,
                                treeUri = treeUri,
                                documentId = docId,
                                folderLabel = name,
                                depth = depth + 1,
                                maxDepth = maxDepth,
                                out = out,
                                seenKeys = seenKeys,
                                tagProbesUsed = probes
                            )
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                            if (ext !in SUPPORTED_EXTS && !mime.startsWith("audio/")) continue
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            val docUriStr = docUri.toString()
                            if (!seenKeys.add("saf_$docUriStr")) continue

                            val nameKey = "${name.lowercase(Locale.ROOT)}|$size"
                            if (size > 0L && seenKeys.contains(nameKey)) continue
                            if (size > 0L) seenKeys.add(nameKey)

                            var title = name.substringBeforeLast('.')
                            var artist = "USB / $folderLabel"
                            var album = folderLabel
                            var dur = 0L

                            if (probes < MAX_TAG_PROBES_PER_SCAN) {
                                probes++
                                val tags = readBasicTagsFromUri(context, docUri)
                                if (tags.title.isNotBlank()) title = tags.title
                                if (tags.artist.isNotBlank()) artist = tags.artist
                                if (tags.album.isNotBlank()) album = tags.album
                                if (tags.durationMs > 0L) dur = tags.durationMs
                            }

                            out.add(
                                MusicTrack(
                                    id = "saf_${docUriStr.hashCode()}",
                                    title = title,
                                    artist = artist,
                                    album = album,
                                    folder = folderLabel,
                                    uri = docUriStr,
                                    artworkUri = "",
                                    durationMs = dur,
                                    sizeBytes = size,
                                    source = "folder",
                                    mimeType = mime.ifBlank { mimeForExt(ext) }
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return probes
    }

    private data class BasicTags(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L
    )

    private fun readBasicTagsFromFile(path: String): BasicTags {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            extractTags(mmr)
        } catch (_: Exception) {
            BasicTags()
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun readBasicTagsFromUri(context: Context, uri: Uri): BasicTags {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            extractTags(mmr)
        } catch (_: Exception) {
            BasicTags()
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun extractTags(mmr: MediaMetadataRetriever): BasicTags {
        val t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
        val a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
        val al = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
        val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        return BasicTags(t, a, al, dur)
    }

    private fun extractFolderLabel(treeUri: Uri): String {
        return try {
            val id = DocumentsContract.getTreeDocumentId(treeUri)
            val tail = id.substringAfterLast(':').substringAfterLast('/')
            if (tail.isNotBlank()) tail else "USB Folder"
        } catch (_: Exception) {
            "USB Folder"
        }
    }

    fun hasMountedUsb(context: Context): Boolean {
        return discoverStorageRoots(context).any { it.second == "usb" }
    }

    fun isUriAccessible(context: Context, uriStr: String): Boolean {
        if (uriStr.isBlank()) return false
        return try {
            val uri = Uri.parse(uriStr)
            if (uri.scheme == "file") {
                val p = uri.path ?: return false
                val f = File(p)
                f.exists() && f.canRead()
            } else {
                val pfd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                if (pfd != null) {
                    pfd.close()
                    true
                } else {
                    false
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getOrLoadAlbumArtBase64(context: Context, trackId: String, uriStr: String, artUriStr: String): String {
        if (trackId.isBlank()) return ""
        val cached = artCache.get(trackId)
        if (cached != null) return cached

        var bmp: Bitmap? = null

        if (uriStr.isNotBlank()) {
            val mmr = MediaMetadataRetriever()
            try {
                val uri = Uri.parse(uriStr)
                if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                    mmr.setDataSource(uri.path)
                } else {
                    mmr.setDataSource(context, uri)
                }
                val bytes = mmr.embeddedPicture
                if (bytes != null && bytes.isNotEmpty()) {
                    bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (_: Exception) {
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }

        if (bmp == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uriStr.startsWith("content://")) {
            try {
                bmp = context.contentResolver.loadThumbnail(Uri.parse(uriStr), Size(256, 256), null)
            } catch (_: Exception) {
            }
        }

        if (bmp == null && artUriStr.isNotBlank()) {
            try {
                val stream = context.contentResolver.openInputStream(Uri.parse(artUriStr))
                if (stream != null) {
                    stream.use { s -> bmp = BitmapFactory.decodeStream(s) }
                }
            } catch (_: Exception) {
            }
        }

        val finalBmp = bmp ?: return ""
        return try {
            val maxDim = 240
            val ratio = minOf(maxDim.toFloat() / finalBmp.width, maxDim.toFloat() / finalBmp.height, 1f)
            val scaled = if (ratio < 1f) {
                Bitmap.createScaledBitmap(
                    finalBmp,
                    (finalBmp.width * ratio).toInt().coerceAtLeast(1),
                    (finalBmp.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                finalBmp
            }
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 76, baos)
            val encoded = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            artCache.put(trackId, encoded)
            encoded
        } catch (_: Exception) {
            ""
        }
    }

    fun clearArtCache() {
        artCache.evictAll()
    }
}
