package com.custom.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Outline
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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController as WidgetMediaController
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var prefs: DashboardPrefs
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    private lateinit var workspaceRow: LinearLayout
    private lateinit var editToolbar: View
    private lateinit var tvToggleCustomize: TextView
    private lateinit var panelLeft: LinearLayout
    private lateinit var panelCenter: LinearLayout
    private lateinit var panelRight: LinearLayout
    private lateinit var leftEditBar: View
    private lateinit var dragHandleCenter: View
    private lateinit var dragHandleRight: View
    private lateinit var btnRemoveCenter: View
    private lateinit var btnRemoveRight: View
    private lateinit var centerViewport: FrameLayout

    private lateinit var widgetClock: View
    private lateinit var widgetWeather: View
    private lateinit var widgetStats: View
    private lateinit var tvWeatherTemp: TextView
    private lateinit var tvWeatherDesc: TextView
    private lateinit var tvWeatherSub: TextView
    private lateinit var tvLeftSpeedValue: TextView
    private lateinit var progressLeftSpeed: ProgressBar
    private lateinit var tvLeftBatteryValue: TextView
    private lateinit var progressLeftBattery: ProgressBar

    private lateinit var tvGpsStatus: TextView
    private lateinit var tvDriveMode: TextView
    private lateinit var tvTopBattery: TextView
    private lateinit var tvNetworkType: TextView
    private lateinit var imgWifi: ImageView
    private lateinit var imgBtStatus: ImageView

    private lateinit var tabMap: TextView
    private lateinit var tabYoutube: TextView
    private lateinit var tabVideo: TextView
    private lateinit var tabGauge: TextView
    private lateinit var tabCustomApp: TextView
    private lateinit var centerWebView: WebView
    private lateinit var mapTopBanner: TextView
    private lateinit var mapBottomBanner: TextView
    private lateinit var videoContainer: FrameLayout
    private lateinit var centerVideoView: VideoView
    private lateinit var videoEmptyPrompt: View
    private lateinit var btnChangeVideoOverlay: View
    private lateinit var speedometerView: SpeedometerView

    private lateinit var tvRightHeader: TextView
    private lateinit var tvBtDevice: TextView
    private lateinit var albumArtWrapper: View
    private lateinit var imgAlbumArt: ImageView
    private lateinit var rightQuickAppsGrid: View
    private lateinit var rightDigitalSpeedBox: View
    private lateinit var tvRightBigSpeed: TextView
    private lateinit var tvTrackTitle: TextView
    private lateinit var tvTrackArtist: TextView
    private lateinit var musicProgress: ProgressBar
    private lateinit var tvMusicTime: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton

    private lateinit var tvTempLeft: TextView
    private lateinit var tvTempRight: TextView
    private lateinit var btnFan: ImageButton
    private lateinit var btnSeatHeat: ImageButton

    private lateinit var dockButtons: List<Triple<FrameLayout, ImageView, View>>

    private var isEditMode = false
    private var mapLoaded = false
    private var lastLat = 35.8327
    private var lastLon = 50.9915
    private var hasGpsFix = false
    private var lastWeatherFetchMs = 0L
    private var currentSpeedKmh = 0f
    private var fanLevel = 1
    private var seatHeatOn = false
    private var shuffleOn = false
    private var repeatOn = false

    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var isListeningSessions = false

    private val statusTicker = object : Runnable {
        override fun run() {
            updateSystemStatusBar()
            updateMediaProgressTick()
            uiHandler.postDelayed(this, 1000L)
        }
    }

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

    private val videoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            playLocalVideo(uri)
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
                if (prefs.centerMode == DashboardPrefs.MODE_YOUTUBE ||
                    prefs.centerMode == DashboardPrefs.MODE_CUSTOM_URL
                ) {
                    if (centerWebView.canGoBack()) {
                        centerWebView.goBack()
                    }
                }
            }
        })

        prefs = DashboardPrefs(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager =
            getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        bindViews()
        applyRoundedClip(centerViewport, 16)
        applyRoundedClip(imgAlbumArt, 16)
        setupWebView()
        setupVideoPlayer()
        setupDragAndDrop()
        setupListeners()
        applyWorkspaceConfiguration()
        switchCenterMode(prefs.centerMode, forceReload = true)
        applyRightLayoutMode(prefs.rightLayoutMode)
        updateClimateUI()
        updateWeatherUI()
        updateSystemStatusBar()
        tvDriveMode.text = "MODE: ${prefs.driveMode}"
    }

    private fun applyRoundedClip(view: View, radiusDp: Int) {
        val radiusPx = dpToPx(radiusDp).toFloat()
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        view.clipToOutline = true
    }

    private fun bindViews() {
        workspaceRow = findViewById(R.id.workspaceRow)
        editToolbar = findViewById(R.id.editToolbar)
        tvToggleCustomize = findViewById(R.id.tvToggleCustomize)
        panelLeft = findViewById(R.id.panelLeft)
        panelCenter = findViewById(R.id.panelCenter)
        panelRight = findViewById(R.id.panelRight)
        leftEditBar = findViewById(R.id.leftEditBar)
        dragHandleCenter = findViewById(R.id.dragHandleCenter)
        dragHandleRight = findViewById(R.id.dragHandleRight)
        btnRemoveCenter = findViewById(R.id.btnRemoveCenter)
        btnRemoveRight = findViewById(R.id.btnRemoveRight)
        centerViewport = findViewById(R.id.centerViewport)

        widgetClock = findViewById(R.id.widgetClock)
        widgetWeather = findViewById(R.id.widgetWeather)
        widgetStats = findViewById(R.id.widgetStats)
        tvWeatherTemp = findViewById(R.id.tvWeatherTemp)
        tvWeatherDesc = findViewById(R.id.tvWeatherDesc)
        tvWeatherSub = findViewById(R.id.tvWeatherSub)
        tvLeftSpeedValue = findViewById(R.id.tvLeftSpeedValue)
        progressLeftSpeed = findViewById(R.id.progressLeftSpeed)
        tvLeftBatteryValue = findViewById(R.id.tvLeftBatteryValue)
        progressLeftBattery = findViewById(R.id.progressLeftBattery)

        tvGpsStatus = findViewById(R.id.tvGpsStatus)
        tvDriveMode = findViewById(R.id.tvDriveMode)
        tvTopBattery = findViewById(R.id.tvTopBattery)
        tvNetworkType = findViewById(R.id.tvNetworkType)
        imgWifi = findViewById(R.id.imgWifi)
        imgBtStatus = findViewById(R.id.imgBtStatus)

        tabMap = findViewById(R.id.tabMap)
        tabYoutube = findViewById(R.id.tabYoutube)
        tabVideo = findViewById(R.id.tabVideo)
        tabGauge = findViewById(R.id.tabGauge)
        tabCustomApp = findViewById(R.id.tabCustomApp)
        centerWebView = findViewById(R.id.centerWebView)
        mapTopBanner = findViewById(R.id.mapTopBanner)
        mapBottomBanner = findViewById(R.id.mapBottomBanner)
        videoContainer = findViewById(R.id.videoContainer)
        centerVideoView = findViewById(R.id.centerVideoView)
        videoEmptyPrompt = findViewById(R.id.videoEmptyPrompt)
        btnChangeVideoOverlay = findViewById(R.id.btnChangeVideoOverlay)
        speedometerView = findViewById(R.id.speedometerView)

        tvRightHeader = findViewById(R.id.tvRightHeader)
        tvBtDevice = findViewById(R.id.tvBtDevice)
        albumArtWrapper = findViewById(R.id.albumArtWrapper)
        imgAlbumArt = findViewById(R.id.imgAlbumArt)
        rightQuickAppsGrid = findViewById(R.id.rightQuickAppsGrid)
        rightDigitalSpeedBox = findViewById(R.id.rightDigitalSpeedBox)
        tvRightBigSpeed = findViewById(R.id.tvRightBigSpeed)
        tvTrackTitle = findViewById(R.id.tvTrackTitle)
        tvTrackArtist = findViewById(R.id.tvTrackArtist)
        musicProgress = findViewById(R.id.musicProgress)
        tvMusicTime = findViewById(R.id.tvMusicTime)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)

        tvTempLeft = findViewById(R.id.tvTempLeft)
        tvTempRight = findViewById(R.id.tvTempRight)
        btnFan = findViewById(R.id.btnFan)
        btnSeatHeat = findViewById(R.id.btnSeatHeat)

        dockButtons = listOf(
            Triple(findViewById(R.id.dockHome), findViewById(R.id.iconDockHome), findViewById(R.id.indDockHome)),
            Triple(findViewById(R.id.dockNav), findViewById(R.id.iconDockNav), findViewById(R.id.indDockNav)),
            Triple(findViewById(R.id.dockMusic), findViewById(R.id.iconDockMusic), findViewById(R.id.indDockMusic)),
            Triple(findViewById(R.id.dockPhone), findViewById(R.id.iconDockPhone), findViewById(R.id.indDockPhone)),
            Triple(findViewById(R.id.dockApps), findViewById(R.id.iconDockApps), findViewById(R.id.indDockApps)),
            Triple(findViewById(R.id.dockSettings), findViewById(R.id.iconDockSettings), findViewById(R.id.indDockSettings))
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        centerWebView.setBackgroundColor(0xFF13171F.toInt())
        centerWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = userAgentString + " CarGlassCockpit/2.0"
        }
        centerWebView.webViewClient = WebViewClient()
        centerWebView.webChromeClient = WebChromeClient()
    }

    private fun setupVideoPlayer() {
        val controller = WidgetMediaController(this)
        controller.setAnchorView(centerVideoView)
        centerVideoView.setMediaController(controller)
        centerVideoView.setOnPreparedListener { mp ->
            mp.isLooping = false
            centerVideoView.start()
        }
        centerVideoView.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun playLocalVideo(uri: Uri) {
        videoEmptyPrompt.visibility = View.GONE
        btnChangeVideoOverlay.visibility = View.VISIBLE
        centerVideoView.setVideoURI(uri)
        centerVideoView.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragAndDrop() {
        val bindHandle: (View, View, String) -> Unit = { handle, panel, tag ->
            handle.setOnTouchListener { v, event ->
                if (isEditMode && event.action == MotionEvent.ACTION_DOWN) {
                    val clip = ClipData.newPlainText("panel", tag)
                    val shadow = View.DragShadowBuilder(panel)
                    ViewCompat.startDragAndDrop(panel, clip, shadow, panel, 0)
                    true
                } else {
                    if (event.action == MotionEvent.ACTION_UP) v.performClick()
                    false
                }
            }
        }

        bindHandle(findViewById(R.id.dragHandleLeft), panelLeft, "LEFT")
        bindHandle(dragHandleCenter, panelCenter, "CENTER")
        bindHandle(dragHandleRight, panelRight, "RIGHT")

        val dropListener = View.OnDragListener { targetView, event ->
            val targetTag = targetView.tag as? String ?: return@OnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    targetView.alpha = 0.65f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    targetView.alpha = 1f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    targetView.alpha = 1f
                    val draggedTag = event.clipData?.getItemAt(0)?.text?.toString()
                    if (draggedTag != null && draggedTag != targetTag) {
                        swapPanels(draggedTag, targetTag)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    targetView.alpha = 1f
                    true
                }
                else -> false
            }
        }

        panelLeft.setOnDragListener(dropListener)
        panelCenter.setOnDragListener(dropListener)
        panelRight.setOnDragListener(dropListener)
    }

    private fun swapPanels(tagA: String, tagB: String) {
        val current = prefs.panelOrder.toMutableList()
        val idxA = current.indexOf(tagA)
        val idxB = current.indexOf(tagB)
        if (idxA in 0..2 && idxB in 0..2) {
            val tmp = current[idxA]
            current[idxA] = current[idxB]
            current[idxB] = tmp
            prefs.panelOrder = current
            applyWorkspaceConfiguration()
        }
    }

    private fun applyWorkspaceConfiguration() {
        val panelMap = mapOf(
            "LEFT" to panelLeft,
            "CENTER" to panelCenter,
            "RIGHT" to panelRight
        )

        workspaceRow.removeAllViews()
        val order = prefs.panelOrder
        val preset = prefs.layoutPreset

        val weights = when (preset) {
            1 -> mapOf("LEFT" to 0.78f, "CENTER" to 1.85f, "RIGHT" to 0.78f)
            2 -> mapOf("LEFT" to 1.15f, "CENTER" to 0.0f, "RIGHT" to 1.15f)
            else -> mapOf("LEFT" to 0.95f, "CENTER" to 1.50f, "RIGHT" to 0.95f)
        }

        order.forEachIndexed { index, tag ->
            val view = panelMap[tag] ?: return@forEachIndexed
            val visible = when (tag) {
                "LEFT" -> prefs.showLeftPanel
                "CENTER" -> prefs.showCenterPanel && preset != 2
                "RIGHT" -> prefs.showRightPanel
                else -> true
            }
            view.visibility = if (visible) View.VISIBLE else View.GONE

            val lp = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                weights[tag] ?: 1f
            )
            val gapPx = dpToPx(6)
            lp.marginStart = if (index == 0) 0 else gapPx
            lp.marginEnd = if (index == order.lastIndex) 0 else gapPx
            view.layoutParams = lp
            workspaceRow.addView(view)
        }

        widgetClock.visibility = if (prefs.showClockWidget) View.VISIBLE else View.GONE
        widgetWeather.visibility = if (prefs.showWeatherWidget) View.VISIBLE else View.GONE
        widgetStats.visibility = if (prefs.showStatsWidget) View.VISIBLE else View.GONE

        applyEditModeVisuals()
    }

    private fun applyEditModeVisuals() {
        editToolbar.visibility = if (isEditMode) View.VISIBLE else View.GONE
        tvToggleCustomize.text =
            getString(if (isEditMode) R.string.customize_done else R.string.customize_edit)

        leftEditBar.visibility = if (isEditMode) View.VISIBLE else View.GONE
        dragHandleCenter.visibility = if (isEditMode) View.VISIBLE else View.GONE
        dragHandleRight.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnRemoveCenter.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnRemoveRight.visibility = if (isEditMode) View.VISIBLE else View.GONE

        panelLeft.setBackgroundResource(if (isEditMode) R.drawable.bg_glass_panel_edit else 0)
        panelCenter.setBackgroundResource(
            if (isEditMode) R.drawable.bg_glass_panel_edit else R.drawable.bg_glass_panel
        )
        panelRight.setBackgroundResource(
            if (isEditMode) R.drawable.bg_glass_panel_edit else R.drawable.bg_glass_panel
        )
    }

    private fun setupListeners() {
        tvDriveMode.setOnClickListener {
            val modes = listOf("COMFORT", "SPORT", "ECO", "NIGHT")
            val next = modes[(modes.indexOf(prefs.driveMode) + 1) % modes.size]
            prefs.driveMode = next
            tvDriveMode.text = "MODE: $next"
        }

        findViewById<View>(R.id.btnToggleCustomize).setOnClickListener {
            isEditMode = !isEditMode
            applyEditModeVisuals()
        }
        findViewById<View>(R.id.btnFinishEdit).setOnClickListener {
            isEditMode = false
            applyEditModeVisuals()
        }
        findViewById<View>(R.id.btnLayoutPreset).setOnClickListener {
            showLayoutPresetDialog()
        }
        findViewById<View>(R.id.btnManageWidgets).setOnClickListener {
            showWidgetsDialog()
        }
        findViewById<View>(R.id.btnResetLayout).setOnClickListener {
            prefs.resetAll()
            isEditMode = false
            applyWorkspaceConfiguration()
            applyRightLayoutMode(0)
            switchCenterMode(DashboardPrefs.MODE_MAP, forceReload = true)
            updateClimateUI()
            Toast.makeText(this, "Workspace reset", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnRemoveLeft).setOnClickListener {
            prefs.showLeftPanel = false
            applyWorkspaceConfiguration()
        }
        btnRemoveCenter.setOnClickListener {
            prefs.showCenterPanel = false
            applyWorkspaceConfiguration()
        }
        btnRemoveRight.setOnClickListener {
            prefs.showRightPanel = false
            applyWorkspaceConfiguration()
        }

        widgetWeather.setOnClickListener {
            prefs.useCelsius = !prefs.useCelsius
            updateWeatherUI()
            updateClimateUI()
            fetchWeatherIfNeeded(force = true)
        }

        tabMap.setOnClickListener { switchCenterMode(DashboardPrefs.MODE_MAP) }
        tabYoutube.setOnClickListener { switchCenterMode(DashboardPrefs.MODE_YOUTUBE) }
        tabVideo.setOnClickListener { switchCenterMode(DashboardPrefs.MODE_VIDEO) }
        tabGauge.setOnClickListener { switchCenterMode(DashboardPrefs.MODE_GAUGE) }
        tabCustomApp.setOnClickListener { showCenterAppSwitcherDialog() }
        mapBottomBanner.setOnClickListener { showCenterAppSwitcherDialog() }

        findViewById<View>(R.id.btnPickVideo).setOnClickListener {
            videoPickerLauncher.launch(arrayOf("video/*"))
        }
        btnChangeVideoOverlay.setOnClickListener {
            videoPickerLauncher.launch(arrayOf("video/*"))
        }

        speedometerView.setOnClickListener {
            speedometerView.resetPeak()
            Toast.makeText(this, "Peak speed reset", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnRightLayout).setOnClickListener {
            val next = (prefs.rightLayoutMode + 1) % 3
            prefs.rightLayoutMode = next
            applyRightLayoutMode(next)
        }
        findViewById<View>(R.id.btnSwapSide).setOnClickListener {
            val order = prefs.panelOrder
            swapPanels(order.first(), order.last())
        }

        findViewById<View>(R.id.btnQuickWaze).setOnClickListener {
            launchFirstInstalled(listOf("com.waze"), "Waze")
        }
        findViewById<View>(R.id.btnQuickMaps).setOnClickListener {
            launchFirstInstalled(listOf("com.google.android.apps.maps"), "Google Maps")
        }
        findViewById<View>(R.id.btnQuickNeshan).setOnClickListener {
            launchFirstInstalled(listOf("org.rajman.neshan.traffic.tehran.navigator"), "Neshan")
        }
        findViewById<View>(R.id.btnQuickZlink).setOnClickListener {
            launchFirstInstalled(
                listOf(
                    "com.zjinnova.zlink",
                    "com.zjinnova.zlink5",
                    "com.syu.carlink",
                    "com.suding.speedplay",
                    "gb.xxy.hr",
                    "com.google.android.projection.gearhead"
                ),
                "ZLink / Android Auto"
            )
        }

        findViewById<View>(R.id.btnPrev).setOnClickListener {
            activeController?.transportControls?.skipToPrevious()
                ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        btnPlayPause.setOnClickListener {
            val ctrl = activeController
            if (ctrl != null) {
                val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) ctrl.transportControls.pause() else ctrl.transportControls.play()
            } else {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
        }
        findViewById<View>(R.id.btnNext).setOnClickListener {
            activeController?.transportControls?.skipToNext()
                ?: sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        btnShuffle.setOnClickListener {
            shuffleOn = !shuffleOn
            btnShuffle.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (shuffleOn) R.color.accent_ice else R.color.text_secondary
                )
            )
        }
        btnRepeat.setOnClickListener {
            repeatOn = !repeatOn
            btnRepeat.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (repeatOn) R.color.accent_ice else R.color.text_secondary
                )
            )
        }
        findViewById<View>(R.id.musicInfoArea).setOnClickListener {
            if (!hasNotificationAccess()) {
                safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        findViewById<View>(R.id.btnTempLeftDown).setOnClickListener {
            prefs.tempLeftF = (prefs.tempLeftF - 1).coerceAtLeast(60)
            updateClimateUI()
        }
        findViewById<View>(R.id.btnTempLeftUp).setOnClickListener {
            prefs.tempLeftF = (prefs.tempLeftF + 1).coerceAtMost(84)
            updateClimateUI()
        }
        findViewById<View>(R.id.btnTempRightDown).setOnClickListener {
            prefs.tempRightF = (prefs.tempRightF - 1).coerceAtLeast(60)
            updateClimateUI()
        }
        findViewById<View>(R.id.btnTempRightUp).setOnClickListener {
            prefs.tempRightF = (prefs.tempRightF + 1).coerceAtMost(84)
            updateClimateUI()
        }
        btnFan.setOnClickListener {
            fanLevel = (fanLevel + 1) % 4
            btnFan.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (fanLevel > 0) R.color.accent_ice else R.color.text_secondary
                )
            )
            Toast.makeText(this, "Fan level: $fanLevel", Toast.LENGTH_SHORT).show()
        }
        btnSeatHeat.setOnClickListener {
            seatHeatOn = !seatHeatOn
            btnSeatHeat.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (seatHeatOn) R.color.accent_amber else R.color.text_secondary
                )
            )
        }

        dockButtons[0].first.setOnClickListener {
            setActiveDockIndex(0)
            if (!prefs.showCenterPanel || !prefs.showLeftPanel || !prefs.showRightPanel) {
                prefs.showLeftPanel = true
                prefs.showCenterPanel = true
                prefs.showRightPanel = true
                applyWorkspaceConfiguration()
            }
        }
        dockButtons[1].first.setOnClickListener {
            setActiveDockIndex(1)
            prefs.showCenterPanel = true
            applyWorkspaceConfiguration()
            switchCenterMode(DashboardPrefs.MODE_MAP)
        }
        dockButtons[2].first.setOnClickListener {
            setActiveDockIndex(2)
            prefs.showRightPanel = true
            prefs.rightLayoutMode = 0
            applyWorkspaceConfiguration()
            applyRightLayoutMode(0)
        }
        dockButtons[3].first.setOnClickListener {
            setActiveDockIndex(3)
            safeStartActivity(Intent(Intent.ACTION_DIAL))
        }
        dockButtons[4].first.setOnClickListener {
            setActiveDockIndex(4)
            startActivity(Intent(this, AppDrawerActivity::class.java))
        }
        dockButtons[5].first.setOnClickListener {
            setActiveDockIndex(5)
            showQuickSettingsDialog()
        }
    }

    private fun setActiveDockIndex(activeIndex: Int) {
        dockButtons.forEachIndexed { idx, triple ->
            val active = idx == activeIndex
            triple.first.setBackgroundResource(
                if (active) R.drawable.bg_dock_item_active else R.drawable.bg_dock_item_idle
            )
            triple.second.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (active) R.color.accent_ice else R.color.text_primary
                )
            )
            triple.third.visibility = if (active) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun switchCenterMode(mode: String, forceReload: Boolean = false) {
        val previous = prefs.centerMode
        prefs.centerMode = mode

        val tabs = mapOf(
            DashboardPrefs.MODE_MAP to tabMap,
            DashboardPrefs.MODE_YOUTUBE to tabYoutube,
            DashboardPrefs.MODE_VIDEO to tabVideo,
            DashboardPrefs.MODE_GAUGE to tabGauge,
            DashboardPrefs.MODE_CUSTOM_URL to tabCustomApp
        )
        tabs.forEach { (key, tv) ->
            val active = key == mode
            tv.setBackgroundResource(
                if (active) R.drawable.bg_glass_chip_active else R.drawable.bg_glass_chip
            )
            tv.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (active) R.color.accent_ice else R.color.text_secondary
                )
            )
        }

        if (mode != DashboardPrefs.MODE_VIDEO && centerVideoView.isPlaying) {
            centerVideoView.pause()
        }

        when (mode) {
            DashboardPrefs.MODE_MAP -> {
                centerWebView.visibility = View.VISIBLE
                mapTopBanner.visibility = View.VISIBLE
                mapBottomBanner.visibility = View.VISIBLE
                videoContainer.visibility = View.GONE
                speedometerView.visibility = View.GONE
                if (!mapLoaded || forceReload || previous != mode) {
                    loadDarkMapHtml(lastLat, lastLon)
                    mapLoaded = true
                }
            }
            DashboardPrefs.MODE_YOUTUBE -> {
                centerWebView.visibility = View.VISIBLE
                mapTopBanner.visibility = View.GONE
                mapBottomBanner.visibility = View.GONE
                videoContainer.visibility = View.GONE
                speedometerView.visibility = View.GONE
                mapLoaded = false
                centerWebView.loadUrl("https://m.youtube.com")
            }
            DashboardPrefs.MODE_VIDEO -> {
                centerWebView.visibility = View.GONE
                mapTopBanner.visibility = View.GONE
                mapBottomBanner.visibility = View.GONE
                videoContainer.visibility = View.VISIBLE
                speedometerView.visibility = View.GONE
                centerWebView.onPause()
            }
            DashboardPrefs.MODE_GAUGE -> {
                centerWebView.visibility = View.GONE
                mapTopBanner.visibility = View.GONE
                mapBottomBanner.visibility = View.GONE
                videoContainer.visibility = View.GONE
                speedometerView.visibility = View.VISIBLE
            }
            DashboardPrefs.MODE_CUSTOM_URL -> {
                centerWebView.visibility = View.VISIBLE
                mapTopBanner.visibility = View.GONE
                mapBottomBanner.visibility = View.GONE
                videoContainer.visibility = View.GONE
                speedometerView.visibility = View.GONE
                mapLoaded = false
                centerWebView.loadUrl(prefs.customUrl)
            }
        }
        if (mode != DashboardPrefs.MODE_VIDEO && mode != DashboardPrefs.MODE_GAUGE) {
            centerWebView.onResume()
        }
    }

    private fun loadDarkMapHtml(lat: Double, lon: Double) {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
              <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
              <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
              <style>
                html, body, #map { margin:0; padding:0; width:100%; height:100%; background:#141923; overflow:hidden; font-family:sans-serif; }
                .leaflet-control-attribution { font-size:8px !important; opacity:0.45; background:transparent !important; color:#9299A5 !important; }
                .car-marker { width:20px; height:20px; border-radius:50%; background:rgba(169,217,245,0.28); border:2px solid #A9D9F5; display:flex; align-items:center; justify-content:center; box-shadow:0 0 12px rgba(169,217,245,0.75); }
                .car-dot { width:8px; height:8px; border-radius:50%; background:#F3F4F6; }
                .offline-grid { position:absolute; inset:0; display:flex; align-items:center; justify-content:center; color:#9299A5; font-size:12px;
                  background-image:linear-gradient(rgba(255,255,255,0.04) 1px, transparent 1px), linear-gradient(90deg, rgba(255,255,255,0.04) 1px, transparent 1px);
                  background-size:28px 28px; }
              </style>
            </head>
            <body>
              <div id="map"><div class="offline-grid" id="offline">Connect Wi-Fi for Live Map Tiles</div></div>
              <script>
                if (typeof L !== 'undefined') {
                  var off = document.getElementById('offline');
                  if (off) off.style.display = 'none';
                  var map = L.map('map', { zoomControl:false }).setView([$lat, $lon], 14);
                  L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png', {
                    maxZoom: 19,
                    subdomains: 'abcd'
                  }).addTo(map);
                  var icon = L.divIcon({ className:'', html:'<div class="car-marker"><div class="car-dot"></div></div>', iconSize:[20,20], iconAnchor:[10,10] });
                  var marker = L.marker([$lat, $lon], { icon:icon }).addTo(map);
                  var path = [[$lat, $lon]];
                  var routeLine = L.polyline(path, { color:'#A9D9F5', weight:4, opacity:0.85 }).addTo(map);
                  window.updateCarPos = function(newLat, newLon) {
                    marker.setLatLng([newLat, newLon]);
                    path.push([newLat, newLon]);
                    if (path.length > 60) path.shift();
                    routeLine.setLatLngs(path);
                    map.panTo([newLat, newLon], { animate:true, duration:0.6 });
                  };
                }
              </script>
            </body>
            </html>
        """.trimIndent()
        centerWebView.loadDataWithBaseURL("https://unpkg.com/", html, "text/html", "UTF-8", null)
    }

    private fun applyRightLayoutMode(mode: Int) {
        when (mode) {
            0 -> {
                tvRightHeader.text = "NOW PLAYING"
                albumArtWrapper.visibility = View.VISIBLE
                rightQuickAppsGrid.visibility = View.GONE
                rightDigitalSpeedBox.visibility = View.GONE
            }
            1 -> {
                tvRightHeader.text = "QUICK LAUNCH"
                albumArtWrapper.visibility = View.GONE
                rightQuickAppsGrid.visibility = View.VISIBLE
                rightDigitalSpeedBox.visibility = View.GONE
            }
            else -> {
                tvRightHeader.text = "SPEED & MEDIA"
                albumArtWrapper.visibility = View.GONE
                rightQuickAppsGrid.visibility = View.GONE
                rightDigitalSpeedBox.visibility = View.VISIBLE
            }
        }
    }

    private fun showCenterAppSwitcherDialog() {
        val options = arrayOf(
            "Open Custom URL inside frame (Neshan/Google/Web)",
            "Launch Waze (Native App)",
            "Launch Google Maps (Native App)",
            "Launch Neshan (Native App)",
            "Launch Balad (Native App)",
            "Launch ZLink / Android Auto",
            "Browse All Apps"
        )
        AlertDialog.Builder(this)
            .setTitle("Center Viewport & Apps")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptCustomUrlDialog()
                    1 -> launchFirstInstalled(listOf("com.waze"), "Waze")
                    2 -> launchFirstInstalled(listOf("com.google.android.apps.maps"), "Google Maps")
                    3 -> launchFirstInstalled(listOf("org.rajman.neshan.traffic.tehran.navigator"), "Neshan")
                    4 -> launchFirstInstalled(listOf("ir.balad", "ir.balad.app"), "Balad")
                    5 -> launchFirstInstalled(
                        listOf("com.zjinnova.zlink", "com.zjinnova.zlink5", "com.syu.carlink", "com.suding.speedplay", "gb.xxy.hr"),
                        "ZLink / Android Auto"
                    )
                    6 -> startActivity(Intent(this, AppDrawerActivity::class.java))
                }
            }
            .show()
    }

    private fun promptCustomUrlDialog() {
        val input = EditText(this).apply {
            setText(prefs.customUrl)
            hint = "https://..."
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Open URL Inside Center Frame")
            .setView(input)
            .setPositiveButton("Open") { _, _ ->
                var url = input.text.toString().trim()
                if (url.isNotEmpty() && !url.startsWith("http")) {
                    url = "https://$url"
                }
                if (url.isNotEmpty()) {
                    prefs.customUrl = url
                    switchCenterMode(DashboardPrefs.MODE_CUSTOM_URL, forceReload = true)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLayoutPresetDialog() {
        val labels = arrayOf(
            "Balanced 3-Column (Liquid Glass)",
            "Wide Center (Map / Video Focus)",
            "Minimal Zen (Clock + Media)"
        )
        AlertDialog.Builder(this)
            .setTitle("Choose Layout Preset")
            .setSingleChoiceItems(labels, prefs.layoutPreset) { dialog, which ->
                prefs.layoutPreset = which
                if (which != 2) prefs.showCenterPanel = true
                applyWorkspaceConfiguration()
                dialog.dismiss()
            }
            .show()
    }

    private fun showWidgetsDialog() {
        val names = arrayOf(
            "Left Panel",
            "Center Viewport",
            "Right Panel",
            "Clock Widget",
            "Weather Widget",
            "Speed & Battery Bars"
        )
        val checked = booleanArrayOf(
            prefs.showLeftPanel,
            prefs.showCenterPanel,
            prefs.showRightPanel,
            prefs.showClockWidget,
            prefs.showWeatherWidget,
            prefs.showStatsWidget
        )
        AlertDialog.Builder(this)
            .setTitle("Show / Hide Widgets & Panels")
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Apply") { _, _ ->
                prefs.showLeftPanel = checked[0]
                prefs.showCenterPanel = checked[1]
                prefs.showRightPanel = checked[2]
                prefs.showClockWidget = checked[3]
                prefs.showWeatherWidget = checked[4]
                prefs.showStatsWidget = checked[5]
                applyWorkspaceConfiguration()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showQuickSettingsDialog() {
        val items = arrayOf(
            "Customize / Drag & Drop Mode",
            "Adjust Screen Brightness",
            "Bluetooth Settings",
            "Android System Settings",
            "Enable Media Info Sync"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings & Cockpit")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        isEditMode = true
                        applyEditModeVisuals()
                    }
                    1 -> showBrightnessDialog()
                    2 -> safeStartActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    3 -> safeStartActivity(Intent(Settings.ACTION_SETTINGS))
                    4 -> safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            .show()
    }

    private fun showBrightnessDialog() {
        val seek = SeekBar(this).apply {
            max = 255
            val current = try {
                Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            } catch (_: Exception) {
                180
            }
            progress = current.coerceIn(15, 255)
            setPadding(48, 36, 48, 24)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val safe = value.coerceAtLeast(15)
                    val lp = window.attributes
                    lp.screenBrightness = safe / 255f
                    window.attributes = lp
                    if (Settings.System.canWrite(this@MainActivity)) {
                        try {
                            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, safe)
                        } catch (_: Exception) {
                        }
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Display Brightness")
            .setView(seek)
            .setPositiveButton("Done", null)
            .setNeutralButton("System Permission") { _, _ ->
                safeStartActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            }
            .show()
    }

    private fun updateClimateUI() {
        if (prefs.useCelsius) {
            val lC = ((prefs.tempLeftF - 32) * 5 / 9f).roundToInt()
            val rC = ((prefs.tempRightF - 32) * 5 / 9f).roundToInt()
            tvTempLeft.text = "$lC°C"
            tvTempRight.text = "$rC°C"
        } else {
            tvTempLeft.text = "${prefs.tempLeftF}°F"
            tvTempRight.text = "${prefs.tempRightF}°F"
        }
    }

    private fun updateWeatherUI() {
        val c = prefs.lastWeatherTempC
        if (c.isNaN()) {
            tvWeatherTemp.text = "--°"
        } else {
            val shown = if (prefs.useCelsius) "${c.roundToInt()}°C" else "${(c * 9 / 5f + 32).roundToInt()}°F"
            tvWeatherTemp.text = shown
        }
        tvWeatherDesc.text = prefs.lastWeatherDesc
        tvWeatherSub.text = if (hasGpsFix) {
            String.format(Locale.US, "Lat %.2f  Lon %.2f", lastLat, lastLon)
        } else {
            "Tap to refresh • °C/°F"
        }
    }

    private fun fetchWeatherIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWeatherFetchMs < 15 * 60 * 1000L) return
        lastWeatherFetchMs = now

        val lat = lastLat
        val lon = lastLon
        bgExecutor.execute {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current_weather=true")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                conn.disconnect()
                val cw = JSONObject(body).getJSONObject("current_weather")
                val tempC = cw.getDouble("temperature").toFloat()
                val code = cw.getInt("weathercode")
                val desc = weatherCodeLabel(code)

                prefs.lastWeatherTempC = tempC
                prefs.lastWeatherDesc = desc
                runOnUiThread { updateWeatherUI() }
            } catch (_: Exception) {
            }
        }
    }

    private fun weatherCodeLabel(code: Int): String = when (code) {
        0 -> "Clear Sky"
        1, 2 -> "Partly Cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55, 61, 63, 65 -> "Rain"
        71, 73, 75 -> "Snow"
        95, 96, 99 -> "Thunderstorm"
        else -> "Live Weather"
    }

    private fun updateSystemStatusBar() {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        if (level >= 0 && scale > 0) {
            val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            tvTopBattery.text = "$pct%"
            tvLeftBatteryValue.text = "$pct%"
            progressLeftBattery.progress = pct
        } else {
            tvTopBattery.text = "12V"
            tvLeftBatteryValue.text = "ACC"
            progressLeftBattery.progress = 100
        }

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNet = cm?.activeNetwork
        val caps = if (cm != null && activeNet != null) cm.getNetworkCapabilities(activeNet) else null
        val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val hasCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        imgWifi.alpha = if (hasWifi) 1f else 0.3f
        tvNetworkType.text = when {
            hasWifi -> "Wi-Fi"
            hasCell -> "LTE"
            else -> "--"
        }

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter: BluetoothAdapter? = btManager?.adapter
        val btEnabled = try {
            btAdapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
        imgBtStatus.alpha = if (btEnabled) 1f else 0.35f
        if (!btEnabled) {
            tvBtDevice.text = "Bluetooth Off"
        } else if (activeController == null) {
            tvBtDevice.text = "Connected Audio"
        }
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveMode()
        checkLocationAndStartGps()
        startMediaSessionListening()
        uiHandler.post(statusTicker)
        fetchWeatherIfNeeded(force = prefs.lastWeatherTempC.isNaN())
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(statusTicker)
        try {
            locationManager.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        stopMediaSessionListening()
    }

    override fun onDestroy() {
        bgExecutor.shutdown()
        centerWebView.destroy()
        super.onDestroy()
    }

    private fun checkLocationAndStartGps() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            startGpsUpdates()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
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
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 600L, 0f, this)
        } catch (_: SecurityException) {
            updateGpsBadge(getString(R.string.gps_no_perm), R.color.accent_red)
        }
    }

    override fun onLocationChanged(location: Location) {
        hasGpsFix = true
        lastLat = location.latitude
        lastLon = location.longitude
        updateGpsBadge(getString(R.string.gps_active), R.color.accent_green)

        val kmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
        currentSpeedKmh = if (kmh < 1.5f) 0f else kmh

        speedometerView.setSpeed(currentSpeedKmh, animate = true)
        tvLeftSpeedValue.text = "${currentSpeedKmh.toInt()} km/h"
        progressLeftSpeed.progress = currentSpeedKmh.toInt().coerceIn(0, 220)
        tvRightBigSpeed.text = currentSpeedKmh.toInt().toString()

        if (prefs.centerMode == DashboardPrefs.MODE_MAP && mapLoaded) {
            mapTopBanner.text = "Live GPS  •  ${currentSpeedKmh.toInt()} km/h"
            mapBottomBanner.text = String.format(Locale.US, "%.4f, %.4f  •  Tap + App", lastLat, lastLon)
            centerWebView.evaluateJavascript("if(window.updateCarPos){window.updateCarPos($lastLat, $lastLon);}", null)
        }
        fetchWeatherIfNeeded(force = false)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {
        updateGpsBadge(getString(R.string.gps_waiting), R.color.accent_amber)
    }

    override fun onProviderDisabled(provider: String) {
        updateGpsBadge(getString(R.string.gps_off), R.color.accent_red)
    }

    private fun updateGpsBadge(text: String, colorRes: Int) {
        tvGpsStatus.text = text
        tvGpsStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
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

        val art: Bitmap? = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (art != null) {
            imgAlbumArt.setImageBitmap(art)
        } else {
            imgAlbumArt.setImageDrawable(null)
            imgAlbumArt.setBackgroundResource(R.drawable.bg_album_placeholder)
        }

        val playing = controller?.playbackState?.state == PlaybackState.STATE_PLAYING ||
            (controller == null && audioManager.isMusicActive)
        btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        updateMediaProgressTick()
    }

    private fun updateMediaProgressTick() {
        val ctrl = activeController ?: run {
            musicProgress.progress = 0
            tvMusicTime.text = "0:00 / 0:00"
            return
        }
        val duration = ctrl.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = ctrl.playbackState
        var pos = state?.position ?: 0L
        if (state?.state == PlaybackState.STATE_PLAYING) {
            val delta = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            pos += (delta * state.playbackSpeed).toLong()
        }
        pos = pos.coerceAtLeast(0L)
        if (duration > 0L) {
            val pct = ((pos * 100f) / duration).toInt().coerceIn(0, 100)
            musicProgress.progress = pct
            tvMusicTime.text = "${formatMs(pos)} / ${formatMs(duration)}"
        } else {
            musicProgress.progress = 0
            tvMusicTime.text = formatMs(pos)
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.US, "%d:%02d", min, sec)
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
        Toast.makeText(this, "$label not found. Hold icon in Apps to verify package.", Toast.LENGTH_LONG).show()
    }

    private fun safeStartActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Action unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
