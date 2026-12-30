package com.custom.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController as M3Controller
import androidx.media3.session.SessionToken as M3SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var webView: WebView
    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private var mediaSessionManager: MediaSessionManager? = null
    private var externalBtController: MediaController? = null
    private var isListeningSessions = false

    // Media3 ExoPlayer Controller connected to foreground MusicPlaybackService
    private var controllerFuture: ListenableFuture<M3Controller>? = null
    private var exoController: M3Controller? = null

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val musicPrefs by lazy {
        getSharedPreferences("obsidian_music_prefs", Context.MODE_PRIVATE)
    }

    @Volatile private var bridgeTrusted = true
    @Volatile private var gpsActive = false
    @Volatile private var speedKmh = 0

    // External Bluetooth / Phone MediaSession fallback state
    @Volatile private var btTrackTitle = ""
    @Volatile private var btTrackArtist = ""
    @Volatile private var btTrackPlaying = false

    // Active audio library & mode
    @Volatile private var musicLibrary: List<MusicTrack> = emptyList()
    private val pickedTracks = ArrayList<MusicTrack>()
    @Volatile private var musicSourceMode = "local"

    // Thread-safe snapshots (safe for @JavascriptInterface background thread!)
    @Volatile private var snapPlaying = false
    @Volatile private var snapPosMs = 0L
    @Volatile private var snapDurMs = 0L
    @Volatile private var snapTitle = ""
    @Volatile private var snapArtist = ""
    @Volatile private var snapAlbum = ""
    @Volatile private var snapSource = ""
    @Volatile private var snapActiveId = ""
    @Volatile private var snapQueueIndex = -1
    @Volatile private var snapQueueSize = 0
    @Volatile private var snapShuffle = false
    @Volatile private var snapRepeatMode = "off"
    @Volatile private var snapHasUsb = false
    @Volatile private var snapUsbCount = 0
    @Volatile private var snapError = ""
    @Volatile private var snapArtDataUrl = ""
    @Volatile private var snapQueueJson = "[]"
    private var lastArtTrackId = ""

    private var usbReceiversRegistered = false
    private var pendingAutoPlayId: String? = null

    private val exoTickRunnable = object : Runnable {
        override fun run() {
            syncExoSnapshot()
            uiHandler.postDelayed(this, 500L)
        }
    }

    private val exoListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncExoSnapshot()
            pushMusicStateToJs()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            snapError = ""
            syncExoSnapshot()
            loadArtworkForActiveTrackAsync()
            pushMusicStateToJs()
            pushQueueToJs()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncExoSnapshot()
            pushMusicStateToJs()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncExoSnapshot()
            pushMusicStateToJs()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            syncExoSnapshot()
            pushMusicStateToJs()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            syncExoSnapshot()
            pushQueueToJs()
        }

        override fun onPlayerError(error: PlaybackException) {
            val message = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "File unavailable (USB disconnected?)"
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "Audio format unsupported on device"
                else -> "Playback error — skipping track"
            }
            snapError = message
            syncExoSnapshot()
            webView.post {
                webView.evaluateJavascript(
                    "if(window.onMusicError){window.onMusicError(${JSONObject.quote(message)});}",
                    null
                )
            }
            val ctrl = exoController
            if (ctrl != null && ctrl.hasNextMediaItem()) {
                uiHandler.postDelayed({
                    try {
                        exoController?.seekToNextMediaItem()
                        exoController?.prepare()
                    } catch (_: Exception) {
                    }
                }, 800L)
            }
        }
    }

    private val usbVolumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_MEDIA_SCANNER_FINISHED) {
                uiHandler.postDelayed({ rescanMusicLibrary(pruneMissingFromQueue = false) }, 600L)
                return
            }
            val mounted = action == Intent.ACTION_MEDIA_MOUNTED
            val removed = action == Intent.ACTION_MEDIA_UNMOUNTED ||
                action == Intent.ACTION_MEDIA_REMOVED ||
                action == Intent.ACTION_MEDIA_BAD_REMOVAL ||
                action == Intent.ACTION_MEDIA_EJECT
            if (!mounted && !removed) return

            val label = intent.data?.lastPathSegment ?: "USB"
            webView.post {
                webView.evaluateJavascript(
                    "if(window.onUsbStatusChanged){window.onUsbStatusChanged($mounted,${JSONObject.quote(label)});}",
                    null
                )
            }
            uiHandler.postDelayed({
                rescanMusicLibrary(pruneMissingFromQueue = removed)
            }, if (mounted) 1500L else 500L)
        }
    }

    private val usbHardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val attached = action == UsbManager.ACTION_USB_DEVICE_ATTACHED
            val detached = action == UsbManager.ACTION_USB_DEVICE_DETACHED
            if (!attached && !detached) return

            webView.post {
                webView.evaluateJavascript(
                    "if(window.onUsbStatusChanged){window.onUsbStatusChanged($attached,'USB OTG');}",
                    null
                )
            }
            uiHandler.postDelayed({
                rescanMusicLibrary(pruneMissingFromQueue = detached)
            }, if (attached) 2200L else 700L)
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) startGpsUpdates()
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = hasAudioStoragePermission()
        pushStoragePermissionToJs(granted)
        rescanMusicLibrary()
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult
        val uri: Uri? = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        callback.onReceiveValue(if (uri != null) arrayOf(uri) else null)
    }

    private val pickMusicFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            persistReadGrant(uri)
            saveFolderUri(uri.toString())
            pushSavedFoldersToJs()
            Toast.makeText(this, "Music / USB folder added", Toast.LENGTH_SHORT).show()
            rescanMusicLibrary()
        }
    }

    private val pickMusicFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                val u = clip.getItemAt(i)?.uri
                if (u != null) uris.add(u)
            }
        } else {
            val single = data.data
            if (single != null) uris.add(single)
        }
        var firstId: String? = null
        for (u in uris) {
            persistReadGrant(u)
            val dispName = queryDisplayName(u)
            val id = "pk_${u.toString().hashCode()}"
            val track = MusicTrack(
                id = id,
                title = dispName.substringBeforeLast('.').ifBlank { "Audio File" },
                artist = "Selected File",
                album = "Picked",
                folder = "Picked Files",
                uri = u.toString(),
                durationMs = 0L,
                source = "picked"
            )
            pickedTracks.removeAll { it.uri == track.uri }
            pickedTracks.add(track)
            if (firstId == null) firstId = id
        }
        if (uris.isNotEmpty()) {
            persistPickedTracks()
            rescanMusicLibrary(autoPlayId = firstId)
        }
    }

    private val btMediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            syncExternalBtState(externalBtController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            syncExternalBtState(externalBtController)
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindExternalBtController(controllers)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        enableImmersiveMode()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("if(window.obsidianBack){window.obsidianBack();}", null)
            }
        })

        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager =
            getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        loadPickedTracks()
        registerUsbReceivers()

        webView = findViewById(R.id.obsidianWebView)
        setupWebView()
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onStart() {
        super.onStart()
        connectExoController()
    }

    override fun onStop() {
        disconnectExoController()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveMode()
        webView.onResume()
        checkLocationAndStartGps()
        startExternalBtListening()
        uiHandler.post(exoTickRunnable)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(exoTickRunnable)
        webView.onPause()
        try {
            locationManager.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        stopExternalBtListening()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(exoTickRunnable)
        unregisterUsbReceivers()
        disconnectExoController()
        bgExecutor.shutdown()
        webView.destroy()
        super.onDestroy()
    }

    private fun connectExoController() {
        if (controllerFuture != null) return
        val token = M3SessionToken(this, ComponentName(this, MusicPlaybackService::class.java))
        val future = M3Controller.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            try {
                val ctrl = future.get()
                exoController = ctrl
                ctrl.addListener(exoListener)
                syncExoSnapshot()
                loadArtworkForActiveTrackAsync()
                pushQueueToJs()
                pushMusicStateToJs()
            } catch (_: Exception) {
                exoController = null
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun disconnectExoController() {
        exoController?.removeListener(exoListener)
        exoController = null
        val f = controllerFuture
        controllerFuture = null
        if (f != null) {
            M3Controller.releaseFuture(f)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setBackgroundColor(Color.parseColor("#080B11"))
        val ws = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.allowFileAccess = true
        ws.allowContentAccess = true
        ws.mediaPlaybackRequiresUserGesture = false
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        ws.cacheMode = WebSettings.LOAD_DEFAULT
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        // Restrict privileged AndroidBridge WebView strictly to local packaged assets
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                return !url.startsWith("file:///android_asset/")
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return !(url.orEmpty().startsWith("file:///android_asset/"))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                bridgeTrusted = url.orEmpty().startsWith("file:///android_asset/")
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        val accept = params?.acceptTypes?.firstOrNull().orEmpty()
                        type = if (accept.contains("image")) "image/*" else "*/*"
                    }
                    fileChooserLauncher.launch(Intent.createChooser(intent, "Select File"))
                    true
                } catch (_: Exception) {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    false
                }
            }
        }
    }

    // ==================== PERSISTENCE & PERMISSIONS ====================
    private fun hasAudioStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestAudioPermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            storagePermissionLauncher.launch(missing.toTypedArray())
        } else {
            pushStoragePermissionToJs(true)
            rescanMusicLibrary()
        }
    }

    private fun persistReadGrant(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }

    private fun getSavedFolderUris(): Set<String> {
        val raw = musicPrefs.getStringSet("saf_folders", emptySet())
        return if (raw != null) HashSet(raw) else emptySet()
    }

    private fun saveFolderUri(uriStr: String) {
        val updated = HashSet(getSavedFolderUris())
        updated.add(uriStr)
        musicPrefs.edit().putStringSet("saf_folders", updated).apply()
    }

    private fun persistPickedTracks() {
        try {
            musicPrefs.edit().putString("picked_tracks_json", MusicTrack.toJsonArray(pickedTracks)).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadPickedTracks() {
        pickedTracks.clear()
        val raw = musicPrefs.getString("picked_tracks_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                pickedTracks.add(
                    MusicTrack(
                        id = o.optString("id"),
                        title = o.optString("title", "Audio File"),
                        artist = o.optString("artist", "Selected File"),
                        album = o.optString("album", "Picked"),
                        folder = o.optString("folder", "Picked Files"),
                        uri = o.optString("uri"),
                        durationMs = o.optLong("durationMs", 0L),
                        source = "picked"
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            val cursor = contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )
            if (cursor != null) {
                cursor.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Audio File"
    }

    // ==================== LIBRARY SCAN & DISCONNECT HANDLING ====================
    private fun rescanMusicLibrary(
        pruneMissingFromQueue: Boolean = false,
        autoPlayId: String? = null
    ) {
        val folders = getSavedFolderUris()
        val pickedCopy = ArrayList(pickedTracks)
        if (autoPlayId != null) pendingAutoPlayId = autoPlayId

        bgExecutor.execute {
            val tracks = MusicLibraryRepository.scanAllAudio(this, folders, pickedCopy)
            val usbMounted = MusicLibraryRepository.hasMountedUsb(this)
            val usbCount = tracks.count { it.source == "usb" }
            musicLibrary = tracks
            snapHasUsb = usbMounted
            snapUsbCount = usbCount

            val json = MusicTrack.toJsonArray(tracks)
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onMusicLibraryUpdated){window.onMusicLibraryUpdated(${JSONObject.quote(json)});}",
                    null
                )
                if (pruneMissingFromQueue) {
                    pruneDisconnectedTracksFromQueue()
                }
                val playId = pendingAutoPlayId
                pendingAutoPlayId = null
                if (playId != null) {
                    val idx = tracks.indexOfFirst { it.id == playId }
                    if (idx >= 0) playFromLibrary(tracks, idx)
                }
                pushMusicStateToJs()
            }
        }
    }

    private fun pruneDisconnectedTracksFromQueue() {
        val ctrl = exoController ?: return
        val count = ctrl.mediaItemCount
        if (count == 0) return

        val validUris = musicLibrary.map { it.uri }.toHashSet()
        val toRemove = ArrayList<Int>()
        for (i in 0 until count) {
            val track = MusicTrack.fromMediaItem(ctrl.getMediaItemAt(i))
            if (track.uri.isNotBlank() && track.uri !in validUris) {
                toRemove.add(i)
            }
        }
        if (toRemove.isEmpty()) return

        val currentIdx = ctrl.currentMediaItemIndex
        val removingActive = currentIdx in toRemove
        for (i in toRemove.asReversed()) {
            ctrl.removeMediaItem(i)
        }
        if (removingActive) {
            if (ctrl.mediaItemCount == 0) {
                ctrl.stop()
                snapPlaying = false
                snapError = "USB disconnected — playback stopped"
            } else {
                ctrl.prepare()
            }
        }
        syncExoSnapshot()
        pushQueueToJs()
        pushMusicStateToJs()
    }

    private fun playFromLibrary(list: List<MusicTrack>, startIndex: Int) {
        val ctrl = exoController
        if (ctrl == null) {
            Toast.makeText(this, "Audio engine initializing — please tap again", Toast.LENGTH_SHORT).show()
            connectExoController()
            return
        }
        if (list.isEmpty()) return
        val safeStart = startIndex.coerceIn(0, list.lastIndex)
        musicSourceMode = "local"
        ctrl.setMediaItems(list.map { it.toMediaItem() }, safeStart, 0L)
        ctrl.prepare()
        ctrl.play()
        syncExoSnapshot()
        loadArtworkForActiveTrackAsync()
        pushQueueToJs()
        pushMusicStateToJs()
    }

    // Must be called on the main thread
    private fun syncExoSnapshot() {
        val ctrl = exoController
        if (ctrl == null) {
            snapPlaying = false
            snapQueueSize = 0
            snapQueueIndex = -1
            return
        }
        try {
            val currentItem = ctrl.currentMediaItem
            snapPlaying = ctrl.isPlaying
            snapPosMs = ctrl.currentPosition.coerceAtLeast(0L)
            val dur = ctrl.duration
            snapDurMs = if (dur > 0L) dur else {
                currentItem?.mediaMetadata?.extras?.getLong(MusicTrack.EXTRA_DURATION_MS, 0L) ?: 0L
            }
            snapQueueSize = ctrl.mediaItemCount
            snapQueueIndex = if (snapQueueSize > 0) ctrl.currentMediaItemIndex else -1
            snapShuffle = ctrl.shuffleModeEnabled
            snapRepeatMode = when (ctrl.repeatMode) {
                Player.REPEAT_MODE_ONE -> "one"
                Player.REPEAT_MODE_ALL -> "all"
                else -> "off"
            }
            if (currentItem != null) {
                val track = MusicTrack.fromMediaItem(currentItem)
                snapActiveId = track.id
                snapTitle = track.title
                snapArtist = track.artist
                snapAlbum = track.album
                snapSource = track.source
            } else {
                snapActiveId = ""
                snapTitle = ""
                snapArtist = ""
                snapAlbum = ""
                snapSource = ""
            }
        } catch (_: Exception) {
        }
    }

    // Must be called on the main thread
    private fun loadArtworkForActiveTrackAsync() {
        val activeId = snapActiveId
        if (activeId.isBlank()) {
            lastArtTrackId = ""
            snapArtDataUrl = ""
            return
        }
        if (activeId == lastArtTrackId) return
        lastArtTrackId = activeId
        snapArtDataUrl = ""
        val currentItem = exoController?.currentMediaItem ?: return
        val track = MusicTrack.fromMediaItem(currentItem)
        bgExecutor.execute {
            val art = MusicLibraryRepository.getOrLoadAlbumArtBase64(
                this,
                track.id,
                track.uri,
                track.artworkUri
            )
            if (snapActiveId == track.id) {
                snapArtDataUrl = art
            }
        }
    }

    private fun buildMusicStateJson(): JSONObject {
        val obj = JSONObject()
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val volPct = ((curVol * 100f) / maxVol).toInt().coerceIn(0, 100)

        if (musicSourceMode == "bt") {
            obj.put("isPlaying", btTrackPlaying)
            obj.put("positionMs", 0L)
            obj.put("durationMs", 0L)
            obj.put("title", btTrackTitle)
            obj.put("artist", btTrackArtist)
            obj.put("album", "")
            obj.put("source", "bt")
            obj.put("activeId", if (btTrackTitle.isNotBlank()) "bt_active" else "")
            obj.put("queueIndex", -1)
            obj.put("queueSize", 0)
            obj.put("shuffle", false)
            obj.put("repeatMode", "off")
        } else {
            obj.put("isPlaying", snapPlaying)
            obj.put("positionMs", snapPosMs)
            obj.put("durationMs", snapDurMs)
            obj.put("title", snapTitle)
            obj.put("artist", snapArtist)
            obj.put("album", snapAlbum)
            obj.put("source", snapSource)
            obj.put("activeId", snapActiveId)
            obj.put("queueIndex", snapQueueIndex)
            obj.put("queueSize", snapQueueSize)
            obj.put("shuffle", snapShuffle)
            obj.put("repeatMode", snapRepeatMode)
        }
        obj.put("hasUsb", snapHasUsb)
        obj.put("usbCount", snapUsbCount)
        obj.put("volumePercent", volPct)
        obj.put("error", snapError)
        return obj
    }

    private fun pushMusicStateToJs() {
        val json = buildMusicStateJson().toString()
        webView.post {
            webView.evaluateJavascript(
                "if(window.onMusicStateUpdated){window.onMusicStateUpdated(${JSONObject.quote(json)});}",
                null
            )
        }
    }

    // Must be called on the main thread
    private fun pushQueueToJs() {
        val ctrl = exoController ?: return
        val list = ArrayList<MusicTrack>()
        for (i in 0 until ctrl.mediaItemCount) {
            list.add(MusicTrack.fromMediaItem(ctrl.getMediaItemAt(i)))
        }
        val json = MusicTrack.toJsonArray(list)
        snapQueueJson = json
        webView.post {
            webView.evaluateJavascript(
                "if(window.onMusicQueueUpdated){window.onMusicQueueUpdated(${JSONObject.quote(json)});}",
                null
            )
        }
    }

    private fun pushSavedFoldersToJs() {
        val arr = JSONArray()
        for (u in getSavedFolderUris()) arr.put(u)
        val json = arr.toString()
        webView.post {
            webView.evaluateJavascript(
                "if(window.onSavedFoldersUpdated){window.onSavedFoldersUpdated(${JSONObject.quote(json)});}",
                null
            )
        }
    }

    private fun pushStoragePermissionToJs(granted: Boolean) {
        webView.post {
            webView.evaluateJavascript(
                "if(window.onStoragePermissionChanged){window.onStoragePermissionChanged($granted);}",
                null
            )
        }
    }

    // ==================== USB RECEIVER REGISTRATION ====================
    private fun registerUsbReceivers() {
        if (usbReceiversRegistered) return
        val volFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED)
            addDataScheme("file")
        }
        val hwFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        try {
            ContextCompat.registerReceiver(this, usbVolumeReceiver, volFilter, ContextCompat.RECEIVER_EXPORTED)
            ContextCompat.registerReceiver(this, usbHardwareReceiver, hwFilter, ContextCompat.RECEIVER_EXPORTED)
            usbReceiversRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterUsbReceivers() {
        if (!usbReceiversRegistered) return
        try { unregisterReceiver(usbVolumeReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(usbHardwareReceiver) } catch (_: Exception) {}
        usbReceiversRegistered = false
    }

    // ==================== JAVASCRIPT BRIDGE ====================
    inner class AndroidBridge {

        @JavascriptInterface
        fun onUiReady() {
            if (!bridgeTrusted) return
            runOnUiThread {
                pushSavedFoldersToJs()
                pushStoragePermissionToJs(hasAudioStoragePermission())
                if (hasAudioStoragePermission()) {
                    rescanMusicLibrary()
                } else {
                    requestAudioPermissions()
                }
                pushQueueToJs()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun getStatusJson(): String {
            val obj = JSONObject()
            if (!bridgeTrusted) return obj.toString()
            try {
                val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val batStr = if (level >= 0 && scale > 0) {
                    val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                    "$pct%"
                } else {
                    "12V"
                }

                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val activeNet = cm?.activeNetwork
                val caps = if (cm != null && activeNet != null) {
                    cm.getNetworkCapabilities(activeNet)
                } else {
                    null
                }
                val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val hasCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

                val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val btAdapter: BluetoothAdapter? = btManager?.adapter
                val btOn = try {
                    btAdapter?.isEnabled == true
                } catch (_: SecurityException) {
                    false
                }

                obj.put("gpsActive", gpsActive)
                obj.put("speedKmh", speedKmh)
                obj.put("battery", batStr)
                obj.put("wifi", hasWifi)
                obj.put("bt", btOn)
                obj.put("network", when {
                    hasWifi -> "Wi-Fi"
                    hasCell -> "LTE"
                    else -> "--"
                })
                obj.put("music", buildMusicStateJson())
            } catch (_: Exception) {
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun scanMusicLibrary() {
            if (!bridgeTrusted) return
            runOnUiThread {
                if (hasAudioStoragePermission()) rescanMusicLibrary() else requestAudioPermissions()
            }
        }

        @JavascriptInterface
        fun requestStoragePermission() {
            if (!bridgeTrusted) return
            runOnUiThread { requestAudioPermissions() }
        }

        @JavascriptInterface
        fun pickMusicFolder() {
            if (!bridgeTrusted) return
            runOnUiThread {
                try {
                    pickMusicFolderLauncher.launch(null)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Folder picker unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun pickMusicFiles() {
            if (!bridgeTrusted) return
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "audio/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    pickMusicFilesLauncher.launch(intent)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "File picker unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun clearSavedMusicFolders() {
            if (!bridgeTrusted) return
            runOnUiThread {
                musicPrefs.edit()
                    .remove("saf_folders")
                    .remove("picked_tracks_json")
                    .apply()
                pickedTracks.clear()
                MusicLibraryRepository.clearArtCache()
                pushSavedFoldersToJs()
                rescanMusicLibrary(pruneMissingFromQueue = true)
            }
        }

        @JavascriptInterface
        fun setMusicSourceMode(mode: String) {
            if (!bridgeTrusted) return
            musicSourceMode = if (mode == "bt") "bt" else "local"
            pushMusicStateToJs()
        }

        @JavascriptInterface
        fun playTrackWithQueue(trackId: String, queueIdsJson: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val mapById = musicLibrary.associateBy { it.id }
                val ordered = ArrayList<MusicTrack>()
                try {
                    val arr = JSONArray(queueIdsJson)
                    for (i in 0 until arr.length()) {
                        val id = arr.getString(i)
                        val track = mapById[id]
                        if (track != null) ordered.add(track)
                    }
                } catch (_: Exception) {
                }
                val finalList = if (ordered.isNotEmpty()) ordered else musicLibrary
                val startIdx = finalList.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
                playFromLibrary(finalList, startIdx)
            }
        }

        @JavascriptInterface
        fun playQueueIndex(index: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (index in 0 until ctrl.mediaItemCount) {
                    musicSourceMode = "local"
                    ctrl.seekTo(index, 0L)
                    ctrl.prepare()
                    ctrl.play()
                    syncExoSnapshot()
                    loadArtworkForActiveTrackAsync()
                    pushMusicStateToJs()
                }
            }
        }

        @JavascriptInterface
        fun addToQueue(trackId: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                val track = musicLibrary.firstOrNull { it.id == trackId } ?: return@runOnUiThread
                ctrl.addMediaItem(track.toMediaItem())
                if (ctrl.playbackState == Player.STATE_IDLE) ctrl.prepare()
                syncExoSnapshot()
                pushQueueToJs()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun playNextInQueue(trackId: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                val track = musicLibrary.firstOrNull { it.id == trackId } ?: return@runOnUiThread
                val insertAt = if (ctrl.mediaItemCount > 0) {
                    (ctrl.currentMediaItemIndex + 1).coerceAtMost(ctrl.mediaItemCount)
                } else {
                    0
                }
                ctrl.addMediaItem(insertAt, track.toMediaItem())
                if (ctrl.playbackState == Player.STATE_IDLE) ctrl.prepare()
                syncExoSnapshot()
                pushQueueToJs()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun removeFromQueue(index: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (index in 0 until ctrl.mediaItemCount) {
                    ctrl.removeMediaItem(index)
                    syncExoSnapshot()
                    pushQueueToJs()
                    pushMusicStateToJs()
                }
            }
        }

        @JavascriptInterface
        fun moveQueueItem(fromIndex: Int, toIndex: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (fromIndex in 0 until ctrl.mediaItemCount && toIndex in 0 until ctrl.mediaItemCount) {
                    ctrl.moveMediaItem(fromIndex, toIndex)
                    syncExoSnapshot()
                    pushQueueToJs()
                    pushMusicStateToJs()
                }
            }
        }

        @JavascriptInterface
        fun clearQueue() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                ctrl.stop()
                ctrl.clearMediaItems()
                lastArtTrackId = ""
                snapArtDataUrl = ""
                snapQueueJson = "[]"
                syncExoSnapshot()
                pushQueueToJs()
                pushMusicStateToJs()
            }
        }

        // Thread-safe: returns main-thread cached queue snapshot (avoids Media3 thread violation!)
        @JavascriptInterface
        fun getQueueJson(): String {
            if (!bridgeTrusted) return "[]"
            return snapQueueJson
        }

        @JavascriptInterface
        fun musicPlayPause() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (ctrl.isPlaying) {
                    ctrl.pause()
                } else {
                    if (ctrl.mediaItemCount == 0 && musicLibrary.isNotEmpty()) {
                        playFromLibrary(musicLibrary, 0)
                        return@runOnUiThread
                    }
                    if (ctrl.playbackState == Player.STATE_ENDED) ctrl.seekTo(0, 0L)
                    ctrl.prepare()
                    ctrl.play()
                }
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun musicNext() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (ctrl.hasNextMediaItem()) {
                    ctrl.seekToNextMediaItem()
                    ctrl.prepare()
                    ctrl.play()
                }
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun musicPrev() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                if (ctrl.currentPosition > 3000L) {
                    ctrl.seekTo(0L)
                } else if (ctrl.hasPreviousMediaItem()) {
                    ctrl.seekToPreviousMediaItem()
                    ctrl.prepare()
                    ctrl.play()
                } else {
                    ctrl.seekTo(0L)
                }
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun musicSeekTo(positionMs: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = exoController ?: return@runOnUiThread
                val maxDur = ctrl.duration.coerceAtLeast(0L)
                val target = positionMs.toLong().coerceIn(0L, if (maxDur > 0L) maxDur else positionMs.toLong())
                ctrl.seekTo(target)
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun musicSetShuffle(enabled: Boolean) {
            if (!bridgeTrusted) return
            runOnUiThread {
                exoController?.shuffleModeEnabled = enabled
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun musicSetRepeatMode(mode: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                exoController?.repeatMode = when (mode) {
                    "one" -> Player.REPEAT_MODE_ONE
                    "all" -> Player.REPEAT_MODE_ALL
                    else -> Player.REPEAT_MODE_OFF
                }
                syncExoSnapshot()
                pushMusicStateToJs()
            }
        }

        @JavascriptInterface
        fun getCurrentAlbumArt(): String {
            if (!bridgeTrusted) return ""
            return snapArtDataUrl
        }

        @JavascriptInterface
        fun setVolumePercent(percent: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val target = ((percent.coerceIn(0, 100) / 100f) * maxVol).toInt().coerceIn(0, maxVol)
                try {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun getInstalledAppsJson(): String {
            if (!bridgeTrusted) return "[]"
            val arr = JSONArray()
            try {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val list = pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != packageName }
                    .sortedBy { it.loadLabel(pm).toString().lowercase() }
                for (info in list) {
                    val item = JSONObject()
                    item.put("label", info.loadLabel(pm).toString())
                    item.put("packageName", info.activityInfo.packageName)
                    arr.put(item)
                }
            } catch (_: Exception) {
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun launchPackage(pkg: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) safeStartActivity(intent)
                else Toast.makeText(this@MainActivity, "App not installed", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun launchFirstInstalled(csvPackages: String, label: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val candidates = csvPackages.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                for (pkg in candidates) {
                    val intent = packageManager.getLaunchIntentForPackage(pkg)
                    if (intent != null) {
                        safeStartActivity(intent)
                        return@runOnUiThread
                    }
                }
                Toast.makeText(
                    this@MainActivity,
                    "$label not found. Check package in Native App Drawer.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        @JavascriptInterface
        fun openDialer() {
            if (!bridgeTrusted) return
            runOnUiThread { safeStartActivity(Intent(Intent.ACTION_DIAL)) }
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            if (!bridgeTrusted) return
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }

        @JavascriptInterface
        fun openWifiSettings() {
            if (!bridgeTrusted) return
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        }

        @JavascriptInterface
        fun openSystemSettings() {
            if (!bridgeTrusted) return
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_SETTINGS)) }
        }

        @JavascriptInterface
        fun openAppDrawer() {
            if (!bridgeTrusted) return
            runOnUiThread { startActivity(Intent(this@MainActivity, AppDrawerActivity::class.java)) }
        }

        @JavascriptInterface
        fun openNotificationAccessSettings() {
            if (!bridgeTrusted) return
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        @JavascriptInterface
        fun requestBrightnessPermission() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                safeStartActivity(intent)
            }
        }

        @JavascriptInterface
        fun setBrightness(percent: Int) {
            if (!bridgeTrusted) return
            runOnUiThread {
                val clamped = percent.coerceIn(10, 100)
                val sysVal = ((clamped / 100f) * 255f).toInt().coerceIn(15, 255)
                val lp = window.attributes
                lp.screenBrightness = clamped / 100f
                window.attributes = lp
                if (Settings.System.canWrite(this@MainActivity)) {
                    try {
                        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, sysVal)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        @JavascriptInterface
        fun mediaPrev() {
            if (!bridgeTrusted) return
            runOnUiThread {
                externalBtController?.transportControls?.skipToPrevious()
                    ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
        }

        @JavascriptInterface
        fun mediaPlayPause() {
            if (!bridgeTrusted) return
            runOnUiThread {
                val ctrl = externalBtController
                if (ctrl != null) {
                    val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                    if (playing) ctrl.transportControls.pause() else ctrl.transportControls.play()
                } else {
                    sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            }
        }

        @JavascriptInterface
        fun mediaNext() {
            if (!bridgeTrusted) return
            runOnUiThread {
                externalBtController?.transportControls?.skipToNext()
                    ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            }
        }

        @JavascriptInterface
        fun shareThemeJson(jsonText: String) {
            if (!bridgeTrusted) return
            runOnUiThread {
                try {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_SUBJECT, "Obsidian OS Theme Backup")
                        putExtra(Intent.EXTRA_TEXT, jsonText)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Save / Share Theme JSON"))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Cannot export theme", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun checkLocationAndStartGps() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) startGpsUpdates()
        else locationPermissionLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    private fun startGpsUpdates() {
        try {
            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                gpsActive = false
                return
            }
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 700L, 0f, this)
        } catch (_: SecurityException) {
            gpsActive = false
        }
    }

    override fun onLocationChanged(location: Location) {
        gpsActive = true
        val kmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
        speedKmh = if (kmh < 1.5f) 0 else kmh.toInt()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {
        gpsActive = false
        speedKmh = 0
    }

    private fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    private fun startExternalBtListening() {
        val manager = mediaSessionManager ?: return
        if (!hasNotificationAccess()) return
        try {
            val component = ComponentName(this, MediaListenerService::class.java)
            if (!isListeningSessions) {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, component)
                isListeningSessions = true
            }
            bindExternalBtController(manager.getActiveSessions(component))
        } catch (_: SecurityException) {
        }
    }

    private fun stopExternalBtListening() {
        if (isListeningSessions) {
            try { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) } catch (_: Exception) {}
            isListeningSessions = false
        }
        externalBtController?.unregisterCallback(btMediaCallback)
        externalBtController = null
    }

    private fun bindExternalBtController(controllers: List<MediaController>?) {
        externalBtController?.unregisterCallback(btMediaCallback)
        externalBtController = controllers?.firstOrNull { it.packageName != packageName }
        externalBtController?.registerCallback(btMediaCallback)
        syncExternalBtState(externalBtController)
    }

    private fun syncExternalBtState(controller: MediaController?) {
        val metadata = controller?.metadata
        btTrackTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        btTrackArtist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        btTrackPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
    }

    private fun sendMediaKey(keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun safeStartActivity(intent: Intent) {
        try { startActivity(intent) }
        catch (_: Exception) { Toast.makeText(this, "Action unavailable on this device", Toast.LENGTH_SHORT).show() }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
