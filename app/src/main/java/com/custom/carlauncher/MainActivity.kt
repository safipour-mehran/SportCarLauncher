package com.custom.carlauncher

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var speedometerView: SpeedometerView
    private lateinit var tvGpsStatus: TextView
    private lateinit var tvTrackTitle: TextView
    private lateinit var tvTrackArtist: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var seekBrightness: SeekBar

    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var isListeningSessions = false

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            startGpsUpdates()
        } else {
            updateGpsBadge(getString(R.string.gps_no_perm), R.color.accent_red)
        }
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            updateMediaUI(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateMediaUI(activeController)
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
                // Stay on home screen
            }
        })

        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        bindViews()
        setupClickListeners()
        setupBrightnessControl()
    }

    private fun bindViews() {
        speedometerView = findViewById(R.id.speedometerView)
        tvGpsStatus = findViewById(R.id.tvGpsStatus)
        tvTrackTitle = findViewById(R.id.tvTrackTitle)
        tvTrackArtist = findViewById(R.id.tvTrackArtist)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        seekBrightness = findViewById(R.id.seekBrightness)
    }

    private fun setupClickListeners() {
        speedometerView.setOnClickListener {
            speedometerView.resetPeak()
            Toast.makeText(this, "Peak speed reset", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnWaze).setOnClickListener {
            launchFirstInstalled(listOf("com.waze"), "Waze")
        }
        findViewById<View>(R.id.btnGoogleMaps).setOnClickListener {
            launchFirstInstalled(listOf("com.google.android.apps.maps"), "Google Maps")
        }
        findViewById<View>(R.id.btnNeshan).setOnClickListener {
            launchFirstInstalled(
                listOf("org.rajman.neshan.traffic.tehran.navigator"),
                "Neshan"
            )
        }
        findViewById<View>(R.id.btnBalad).setOnClickListener {
            launchFirstInstalled(
                listOf("ir.balad", "ir.balad.app"),
                "Balad"
            )
        }

        findViewById<View>(R.id.btnAndroidAuto).setOnClickListener {
            launchFirstInstalled(
                listOf(
                    "com.zjinnova.zlink",
                    "com.zjinnova.zlink5",
                    "com.syu.carlink",
                    "com.suding.speedplay",
                    "gb.xxy.hr",
                    "com.google.android.projection.gearhead"
                ),
                "Android Auto / ZLink"
            )
        }

        findViewById<View>(R.id.btnBluetooth).setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_SETTINGS))
        }
        findViewById<View>(R.id.btnAllApps).setOnClickListener {
            startActivity(Intent(this, AppDrawerActivity::class.java))
        }

        findViewById<View>(R.id.btnPrev).setOnClickListener {
            val ctrl = activeController
            if (ctrl != null) ctrl.transportControls.skipToPrevious()
            else sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        btnPlayPause.setOnClickListener {
            val ctrl = activeController
            if (ctrl != null) {
                val isPlaying = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                if (isPlaying) ctrl.transportControls.pause()
                else ctrl.transportControls.play()
            } else {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
        }
        findViewById<View>(R.id.btnNext).setOnClickListener {
            val ctrl = activeController
            if (ctrl != null) ctrl.transportControls.skipToNext()
            else sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }

        findViewById<View>(R.id.musicInfoArea).setOnClickListener {
            if (!hasNotificationAccess()) {
                safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                Toast.makeText(
                    this,
                    "Enable Car Launcher Media Sync for track info",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun setupBrightnessControl() {
        val current = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Settings.SettingNotFoundException) {
            180
        }
        seekBrightness.progress = current.coerceIn(10, 255)

        findViewById<View>(R.id.btnBrightnessIcon).setOnClickListener {
            if (!Settings.System.canWrite(this)) {
                openWriteSettingsPermission()
            }
        }

        seekBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val safeValue = progress.coerceAtLeast(10)

                val lp = window.attributes
                lp.screenBrightness = safeValue / 255f
                window.attributes = lp

                if (Settings.System.canWrite(this@MainActivity)) {
                    try {
                        Settings.System.putInt(
                            contentResolver,
                            Settings.System.SCREEN_BRIGHTNESS,
                            safeValue
                        )
                    } catch (_: Exception) {
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!Settings.System.canWrite(this@MainActivity)) {
                    Toast.makeText(
                        this@MainActivity,
                        "Tap the sun icon to allow system-wide brightness",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    private fun openWriteSettingsPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        safeStartActivity(intent)
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveMode()
        checkLocationAndStartGps()
        startMediaSessionListening()
    }

    override fun onPause() {
        super.onPause()
        try {
            locationManager.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        stopMediaSessionListening()
    }

    private fun checkLocationAndStartGps() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted || coarseGranted) {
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
                updateGpsBadge(getString(R.string.gps_off), R.color.accent_red)
                return
            }
            updateGpsBadge(getString(R.string.gps_waiting), R.color.accent_amber)
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                400L,
                0f,
                this
            )
        } catch (_: SecurityException) {
            updateGpsBadge(getString(R.string.gps_no_perm), R.color.accent_red)
        }
    }

    override fun onLocationChanged(location: Location) {
        updateGpsBadge(getString(R.string.gps_active), R.color.accent_green)
        val kmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
        speedometerView.setSpeed(if (kmh < 1.5f) 0f else kmh, animate = true)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
    }

    override fun onProviderEnabled(provider: String) {
        updateGpsBadge(getString(R.string.gps_waiting), R.color.accent_amber)
    }

    override fun onProviderDisabled(provider: String) {
        updateGpsBadge(getString(R.string.gps_off), R.color.accent_red)
        speedometerView.setSpeed(0f, animate = true)
    }

    private fun updateGpsBadge(text: String, colorRes: Int) {
        tvGpsStatus.text = text
        tvGpsStatus.setTextColor(ContextCompat.getColor(this, colorRes))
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
        if (!hasNotificationAccess()) {
            tvTrackTitle.text = getString(R.string.music_ready)
            tvTrackArtist.text = getString(R.string.music_tap_to_sync)
            return
        }
        try {
            val component = ComponentName(this, MediaListenerService::class.java)
            if (!isListeningSessions) {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, component)
                isListeningSessions = true
            }
            bindActiveController(manager.getActiveSessions(component))
        } catch (_: SecurityException) {
            tvTrackArtist.text = getString(R.string.music_tap_to_sync)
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
        updateMediaUI(activeController)
    }

    private fun updateMediaUI(controller: MediaController?) {
        val metadata = controller?.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)

        tvTrackTitle.text = if (!title.isNullOrBlank()) title else getString(R.string.music_no_track)
        tvTrackArtist.text = if (!artist.isNullOrBlank()) artist else getString(R.string.music_ready)

        val isPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING ||
            (controller == null && audioManager.isMusicActive)
        btnPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun sendMediaKey(keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun launchFirstInstalled(candidates: List<String>, label: String) {
        for (pkg in candidates) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                safeStartActivity(intent)
                return
            }
        }
        Toast.makeText(
            this,
            "$label not found. Check exact package name in All Apps.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun safeStartActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Cannot open screen on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}
