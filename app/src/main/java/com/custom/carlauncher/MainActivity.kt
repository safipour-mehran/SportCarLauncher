package com.custom.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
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
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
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
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var webView: WebView
    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var isListeningSessions = false

    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    @Volatile
    private var gpsActive: Boolean = false

    @Volatile
    private var speedKmh: Int = 0

    @Volatile
    private var trackTitle: String = ""

    @Volatile
    private var trackArtist: String = ""

    @Volatile
    private var trackPlaying: Boolean = false

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            startGpsUpdates()
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        val uri: Uri? = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data
        } else {
            null
        }
        if (uri != null) {
            callback.onReceiveValue(arrayOf(uri))
        } else {
            callback.onReceiveValue(null)
        }
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            syncMediaState(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            syncMediaState(activeController)
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindActiveController(controllers)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        enableImmersiveMode()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "if(window.obsidianBack){window.obsidianBack();}",
                    null
                )
            }
        })

        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager =
            getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        webView = findViewById(R.id.obsidianWebView)
        setupWebView()
        webView.loadUrl("file:///android_asset/index.html")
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
        webView.webViewClient = WebViewClient()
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

    inner class AndroidBridge {

        @JavascriptInterface
        fun getStatusJson(): String {
            val obj = JSONObject()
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
                obj.put("trackTitle", trackTitle)
                obj.put("trackArtist", trackArtist)
                obj.put("isPlaying", trackPlaying)
            } catch (_: Exception) {
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun getInstalledAppsJson(): String {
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
            runOnUiThread {
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    safeStartActivity(intent)
                } else {
                    Toast.makeText(this@MainActivity, "App not installed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun launchFirstInstalled(csvPackages: String, label: String) {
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
            runOnUiThread { safeStartActivity(Intent(Intent.ACTION_DIAL)) }
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }

        @JavascriptInterface
        fun openWifiSettings() {
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        }

        @JavascriptInterface
        fun openSystemSettings() {
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_SETTINGS)) }
        }

        @JavascriptInterface
        fun openAppDrawer() {
            runOnUiThread { startActivity(Intent(this@MainActivity, AppDrawerActivity::class.java)) }
        }

        @JavascriptInterface
        fun openNotificationAccessSettings() {
            runOnUiThread { safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        @JavascriptInterface
        fun requestBrightnessPermission() {
            runOnUiThread {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                safeStartActivity(intent)
            }
        }

        @JavascriptInterface
        fun setBrightness(percent: Int) {
            runOnUiThread {
                val clamped = percent.coerceIn(10, 100)
                val sysVal = ((clamped / 100f) * 255f).toInt().coerceIn(15, 255)
                val lp = window.attributes
                lp.screenBrightness = clamped / 100f
                window.attributes = lp

                if (Settings.System.canWrite(this@MainActivity)) {
                    try {
                        Settings.System.putInt(
                            contentResolver,
                            Settings.System.SCREEN_BRIGHTNESS,
                            sysVal
                        )
                    } catch (_: Exception) {
                    }
                }
            }
        }

        @JavascriptInterface
        fun mediaPrev() {
            runOnUiThread {
                activeController?.transportControls?.skipToPrevious()
                    ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
        }

        @JavascriptInterface
        fun mediaPlayPause() {
            runOnUiThread {
                val ctrl = activeController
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
            runOnUiThread {
                activeController?.transportControls?.skipToNext()
                    ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            }
        }

        @JavascriptInterface
        fun shareThemeJson(jsonText: String) {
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

    override fun onResume() {
        super.onResume()
        enableImmersiveMode()
        webView.onResume()
        checkLocationAndStartGps()
        startMediaSessionListening()
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
        try {
            locationManager.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        stopMediaSessionListening()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    private fun checkLocationAndStartGps() {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            startGpsUpdates()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun startGpsUpdates() {
        try {
            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                gpsActive = false
                return
            }
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                700L,
                0f,
                this
            )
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
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return enabled.contains(packageName)
    }

    private fun startMediaSessionListening() {
        val manager = mediaSessionManager ?: return
        if (!hasNotificationAccess()) return
        try {
            val component = ComponentName(this, MediaListenerService::class.java)
            if (!isListeningSessions) {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, component)
                isListeningSessions = true
            }
            bindActiveController(manager.getActiveSessions(component))
        } catch (_: SecurityException) {
        }
    }

    private fun stopMediaSessionListening() {
        if (isListeningSessions) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            } catch (_: Exception) {
            }
            isListeningSessions = false
        }
        activeController?.unregisterCallback(mediaCallback)
        activeController = null
    }

    private fun bindActiveController(controllers: List<MediaController>?) {
        activeController?.unregisterCallback(mediaCallback)
        activeController = controllers?.firstOrNull()
        activeController?.registerCallback(mediaCallback)
        syncMediaState(activeController)
    }

    private fun syncMediaState(controller: MediaController?) {
        val metadata = controller?.metadata
        trackTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        trackArtist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        trackPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING ||
            (controller == null && audioManager.isMusicActive)
    }

    private fun sendMediaKey(keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun safeStartActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Action unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
