package com.lsfg.android.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import com.lsfg.android.R
import com.lsfg.android.benchmark.BenchmarkController
import com.lsfg.android.benchmark.BenchmarkLogWriter
import com.lsfg.android.prefs.CaptureSource
import com.lsfg.android.prefs.LsfgPreferences
import com.lsfg.android.prefs.PacingDefaults
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LsfgForegroundService : Service() {

    private var projection: MediaProjection? = null
    private var capture: CaptureEngine? = null
    private var shizukuCapture: ShizukuCaptureEngine? = null
    private var rootCapture: RootCaptureEngine? = null
    private var overlay: OverlayManager? = null
    private var drawer: SettingsDrawerOverlay? = null
    private var targetPkgPending: String? = null
    private var initialCaptureStarted: Boolean = false
    private var lsfgContextActive: Boolean = false
    private var lastSurface: Surface? = null
    private var lastSurfaceW: Int = 0
    private var lastSurfaceH: Int = 0
    @Volatile
    private var activeRenderW: Int = 0
    @Volatile
    private var activeRenderH: Int = 0
    @Volatile
    private var reinitInFlight: Boolean = false
    @Volatile
    private var reinitDoneLatch: CountDownLatch? = null
    @Volatile
    private var reinitRequested: Boolean = false
    @Volatile
    private var pendingReinitW: Int = 0
    @Volatile
    private var pendingReinitH: Int = 0
    @Volatile
    private var shuttingDown: Boolean = false
    @Volatile
    private var pendingFpsCounter: Boolean = false
    @Volatile
    private var benchmarkRequested: Boolean = false
    @Volatile
    private var benchmarkStarted: Boolean = false
    private var benchmarkProgressPoller: Runnable? = null
    private var pendingPrivilegedVideoStart: ShizukuVideoStart? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        registerDisplayListener()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        propagateDisplayChange()
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val dm = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                propagateDisplayChange()
            }
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        runCatching { dm.registerDisplayListener(listener, mainHandler) }
            .onSuccess { displayListener = listener }
            .onFailure { LsfgLog.w(TAG, "registerDisplayListener failed", it) }
    }

    private fun unregisterDisplayListener() {
        val l = displayListener ?: return
        displayListener = null
        val dm = getSystemService(DisplayManager::class.java) ?: return
        runCatching { dm.unregisterDisplayListener(l) }
    }

    private fun propagateDisplayChange() {
        mainHandler.post {
            runCatching { overlay?.onDisplayConfigurationChanged() }
                .onFailure { LsfgLog.w(TAG, "overlay.onDisplayConfigurationChanged failed", it) }
            runCatching { drawer?.onDisplayConfigurationChanged() }
                .onFailure { LsfgLog.w(TAG, "drawer.onDisplayConfigurationChanged failed", it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LsfgLog.i(TAG, "onStartCommand action=${intent?.action} startId=$startId")
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> {
                LsfgLog.i(TAG, "ACTION_STOP received — stopSelf()")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        LsfgLog.i(TAG, "onDestroy — tearing down service (caller triggered stopSelf or system killed us)")
        super.onDestroy()
        unregisterDisplayListener()
        shuttingDown = true
        stopBenchmarkProgressPoller()
        val latch = reinitDoneLatch
        if (latch != null && reinitInFlight) {
            val finished = latch.await(1500, TimeUnit.MILLISECONDS)
            if (!finished) {
                LsfgLog.w(TAG, "onDestroy: reinit still in flight after 1.5s — proceeding anyway")
            }
        }
        capture?.stop()
        capture = null
        shizukuCapture?.stop()
        shizukuCapture = null
        rootCapture?.stop()
        rootCapture = null
        runCatching { NativeBridge.setShizukuTimingEnabled(false) }
            .onFailure { LsfgLog.w(TAG, "setShizukuTimingEnabled(false) failed during teardown", it) }
        if (lsfgContextActive) {
            runCatching { NativeBridge.setOutputSurface(null, 0, 0) }
            runCatching { NativeBridge.destroyContext() }
            lsfgContextActive = false
        }
        drawer?.hide()
        drawer = null
        overlay?.hide()
        overlay = null
        projection?.stop()
        projection = null
        AutoOverlayController.onSessionStopped(applicationContext)
    }

    private fun handleStart(intent: Intent) {
        val captureSource = CaptureSource.fromPref(intent.getStringExtra(EXTRA_CAPTURE_SOURCE))
        val isPrivilegedCapture = captureSource == CaptureSource.SHIZUKU || captureSource == CaptureSource.ROOT
        runCatching { NativeBridge.setShizukuTimingEnabled(isPrivilegedCapture) }
            .onFailure { LsfgLog.w(TAG, "setShizukuTimingEnabled($isPrivilegedCapture) failed", it) }
        val usesMediaProjectionVideo = captureSource == CaptureSource.MEDIA_PROJECTION
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (usesMediaProjectionVideo) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            0
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type != 0) {
            startForeground(NOTIF_ID, buildNotification(), type)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        }
        val targetPkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
        val initialFpsCounter = intent.getBooleanExtra(EXTRA_FPS_COUNTER, false)
        benchmarkRequested = intent.getBooleanExtra(EXTRA_BENCHMARK_REQUESTED, false)
        benchmarkStarted = false
        if (usesMediaProjectionVideo && (data == null || resultCode == 0)) {
            LsfgLog.e(TAG, "Missing MediaProjection result intent; stopping")
            stopSelf()
            return
        }

        val proj = if (usesMediaProjectionVideo) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mpm.getMediaProjection(resultCode, data!!).also {
                projection = it
                it.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        LsfgLog.i(TAG, "MediaProjection.onStop")
                        stopSelf()
                    }
                }, mainHandler)
            }
        } else {
            null
        }

        val ov = OverlayManager(this)
        overlay = ov
        targetPkgPending = targetPkg
        initialCaptureStarted = false

        AutoOverlayController.onSessionStarted(targetPkg)

        val cap = if (proj != null) CaptureEngine(this, proj) else null
        capture = cap
        val shizukuCap = if (captureSource == CaptureSource.SHIZUKU) {
            ShizukuCaptureEngine(this).also { engine ->
                engine.setErrorListener { msg ->
                    LsfgLog.w(TAG, msg)
                    ov.updateStatus(msg)
                }
            }
        } else null
        shizukuCapture = shizukuCap
        val rootCap = if (captureSource == CaptureSource.ROOT) {
            RootCaptureEngine(this).also { engine ->
                engine.setErrorListener { msg ->
                    LsfgLog.w(TAG, msg)
                    ov.updateStatus(msg)
                }
            }
        } else null
        rootCapture = rootCap
        cap?.setFpsListener { captured, posted -> ov.updateFps(captured, posted) }
        cap?.setFrameGraphListener { realFps, genFps ->
            ov.pushFrameGraphSample(realFps, genFps)
        }
        shizukuCap?.setFpsListener { captured, posted -> ov.updateFps(captured, posted) }
        shizukuCap?.setFrameGraphListener { realFps, genFps ->
            ov.pushFrameGraphSample(realFps, genFps)
        }
        rootCap?.setFpsListener { captured, posted -> ov.updateFps(captured, posted) }
        rootCap?.setFrameGraphListener { realFps, genFps ->
            ov.pushFrameGraphSample(realFps, genFps)
        }
        val persistedLsfgEnabled = com.lsfg.android.prefs.LsfgPreferences(this).load().lsfgEnabled
        if (!persistedLsfgEnabled) {
            cap?.frameGenBypass = true
            runCatching { NativeBridge.setBypass(true) }
                .onFailure { LsfgLog.w(TAG, "initial setBypass failed", it) }
            ov.updateStatus("LSFG: bypass (raw capture)")
        }

        ov.onSurfaceReady { surface, w, h ->
            val sameAsLast = surface === lastSurface && w == lastSurfaceW && h == lastSurfaceH
            LsfgLog.i(TAG, "onSurfaceReady ${w}x${h} initial=$initialCaptureStarted sameAsLast=$sameAsLast")
            if (sameAsLast && initialCaptureStarted) {
                LsfgLog.i(TAG, "onSurfaceReady coalesced — identical Surface, skipping retarget")
                return@onSurfaceReady
            }
            lastSurface = surface
            lastSurfaceW = w
            lastSurfaceH = h
            runCatching { NativeBridge.setOutputSurface(surface, w, h) }
                .onFailure { LsfgLog.w(TAG, "setOutputSurface failed", it) }

            if (!initialCaptureStarted) {
                initialCaptureStarted = true
                if (cap != null) {
                    LsfgLog.i(TAG, "Starting ImageReader capture first to consume MediaProjection token")
                    cap.setLsfgNativeInputEnabled(false)
                    cap.setLsfgMode(w, h)
                }
                ov.updateStatus("LSFG: starting ${w}×${h}…")

                val cfg = LsfgPreferences(this).load()
                val cacheDir = File(filesDir, "spirv").absolutePath
                val pacing = PacingDefaults.forPreset(
                    cfg.pacingPreset,
                    PacingDefaults.Params(cfg.emaAlpha, cfg.outlierRatio, cfg.vsyncSlackMs, cfg.queueDepth),
                )
                val rc = runCatching {
                    NativeBridge.initContext(
                        cacheDir = cacheDir,
                        width = w,
                        height = h,
                        multiplier = cfg.multiplier,
                        flowScale = cfg.flowScale,
                        performance = cfg.performanceMode,
                        hdr = cfg.hdrMode,
                        antiArtifacts = cfg.antiArtifacts,
                        framegenFp16 = cfg.framegenFp16,
                        npuPostProcessing = cfg.npuPostProcessingEnabled,
                        npuPreset = cfg.npuPostProcessingPreset.nativeValue,
                        npuUpscaleFactor = cfg.npuUpscaleFactor,
                        npuAmount = cfg.npuAmount,
                        npuRadius = cfg.npuRadius,
                        npuThreshold = cfg.npuThreshold,
                        npuFp16 = cfg.npuFp16,
                        cpuPostProcessing = cfg.cpuPostProcessingEnabled,
                        cpuPreset = cfg.cpuPostProcessingPreset.nativeValue,
                        cpuStrength = cfg.cpuStrength,
                        cpuSaturation = cfg.cpuSaturation,
                        cpuVibrance = cfg.cpuVibrance,
                        cpuVignette = cfg.cpuVignette,
                        gpuPostProcessing = cfg.gpuPostProcessingEnabled,
                        gpuStage = cfg.gpuPostProcessingStage.nativeValue,
                        gpuMethod = cfg.gpuPostProcessingMethod.nativeValue,
                        gpuUpscaleFactor = cfg.gpuUpscaleFactor,
                        gpuSharpness = cfg.gpuSharpness,
                        gpuStrength = cfg.gpuStrength,
                        targetFpsCap = cfg.targetFpsCap,
                        emaAlpha = pacing.emaAlpha,
                        outlierRatio = pacing.outlierRatio,
                        vsyncSlackMs = pacing.vsyncSlackMs,
                        queueDepth = pacing.queueDepth,
                    )
                }.getOrElse { e ->
                    LsfgLog.w(TAG, "initContext threw", e)
                    -1
                }
                when {
                    rc == 0 -> {
                        lsfgContextActive = true
                        activeRenderW = w
                        activeRenderH = h
                        cap?.setLsfgNativeInputEnabled(true)
                        if (isPrivilegedCapture) {
                            pendingPrivilegedVideoStart = ShizukuVideoStart(w, h, cfg)
                        }
                        ov.updateStatus("LSFG: frame-gen active ${w}×${h} ×${cfg.multiplier}")
                        maybeStartBenchmark()
                    }
                    rc > 0 -> {
                        LsfgLog.w(TAG, "initContext rc=$rc — framegen disabled, staying in mirror mode")
                        lsfgContextActive = true
                        if (isPrivilegedCapture) {
                            activeRenderW = 0
                            activeRenderH = 0
                            pendingPrivilegedVideoStart = ShizukuVideoStart(w, h, cfg)
                            val label = if (captureSource == CaptureSource.ROOT) "Root" else "Shizuku"
                            ov.updateStatus("LSFG: $label mirror ${w}×${h} (GPU lacks required Vulkan ext)")
                        } else if (cap != null) {
                            cap.setSurface(surface, w, h)
                            activeRenderW = 0
                            activeRenderH = 0
                            ov.updateStatus("LSFG: mirror ${w}×${h} (GPU lacks required Vulkan ext)")
                        } else {
                            activeRenderW = 0
                            activeRenderH = 0
                            ov.updateStatus("LSFG: frame-gen unavailable (init rc=$rc)")
                        }
                    }
                    else -> {
                        LsfgLog.w(TAG, "initContext failed rc=$rc — staying in mirror mode")
                        activeRenderW = 0
                        activeRenderH = 0
                        if (isPrivilegedCapture && rc > 0) {
                            pendingPrivilegedVideoStart = ShizukuVideoStart(w, h, cfg)
                            val label = if (captureSource == CaptureSource.ROOT) "Root" else "Shizuku"
                            ov.updateStatus("LSFG: $label mirror active ${w}×${h} (init rc=$rc)")
                        } else if (cap != null) {
                            ov.updateStatus("LSFG: mirror active ${w}×${h} (init rc=$rc)")
                        } else {
                            ov.updateStatus("LSFG: init failed (rc=$rc)")
                        }
                    }
                }
                val pkg = targetPkgPending
                LsfgLog.i(TAG, "About to launch target: pkg=$pkg")
                if (pkg != null) {
                    targetPkgPending = null
                    launchTarget(pkg)
                    pendingPrivilegedVideoStart?.let { start ->
                        pendingPrivilegedVideoStart = null
                        mainHandler.postDelayed({
                            startShizukuVideo(shizukuCap, pkg, start.width, start.height, start.cfg)
                            startRootVideo(rootCap, pkg, start.width, start.height, start.cfg)
                        }, 500L)
                    }
                    mainHandler.postDelayed({ overlay?.bringToFront() }, 150)
                    mainHandler.postDelayed({ overlay?.bringToFront() }, 600)
                    mainHandler.postDelayed({ overlay?.bringToFront() }, 1500)
                } else {
                    LsfgLog.w(TAG, "No target package set — overlay will show but no app is launched")
                }
                if (pendingFpsCounter) {
                    pendingFpsCounter = false
                    runCatching {
                        when {
                            captureSource == CaptureSource.SHIZUKU -> shizukuCap?.startFpsCounter()
                            captureSource == CaptureSource.ROOT -> rootCap?.startFpsCounter()
                            else -> cap?.startFpsCounter()
                        }
                    }.onFailure { LsfgLog.w(TAG, "startFpsCounter failed", it) }
                }
            } else if (!lsfgContextActive || activeRenderW == 0) {
                cap?.setSurface(surface, w, h)
            } else if (w != activeRenderW || h != activeRenderH) {
                LsfgLog.i(TAG, "Surface geometry changed ${activeRenderW}x${activeRenderH} -> ${w}x${h}; reinitializing LSFG context")
                reinitLsfgContext(w, h)
            }
        }
        ov.onSurfaceLost {
            LsfgLog.i(TAG, "onSurfaceLost — detaching output until a new Surface arrives")
            lastSurface = null
            runCatching { NativeBridge.setOutputSurface(null, 0, 0) }
            if (!lsfgContextActive) {
                capture?.clearSurface()
            }
        }
        ov.show()

        val effectiveFpsCounter = initialFpsCounter || benchmarkRequested
        if (effectiveFpsCounter) {
            ov.setFpsVisible(true)
        }
        pendingFpsCounter = effectiveFpsCounter
        if (benchmarkRequested) {
            ov.setBenchmarkProgressVisible(true)
            ov.updateBenchmarkProgress(getString(R.string.benchmark_preparing), 0L, 1L)
        }

        val initialFrameGraph = LsfgPreferences(this).load().frameGraphEnabled
        if (initialFrameGraph) {
            ov.setFrameGraphVisible(true)
            when {
                captureSource == CaptureSource.SHIZUKU -> shizukuCapture?.startFrameGraph()
                captureSource == CaptureSource.ROOT -> rootCapture?.startFrameGraph()
                else -> capture?.startFrameGraph()
            }
        }

        val overlayMode = LsfgPreferences(this).load().overlayMode
        val dr = SettingsDrawerOverlay(this, overlayMode)
        dr.setBypassListener { bypass ->
            LsfgLog.i(TAG, "frameGenBypass=$bypass")
            capture?.frameGenBypass = bypass
            runCatching { NativeBridge.setBypass(bypass) }
                .onFailure { LsfgLog.w(TAG, "setBypass failed", it) }
            ov.updateStatus(if (bypass) "LSFG: bypass (raw capture)" else "LSFG: frame-gen active")
        }
        dr.setStopOverlayListener {
            LsfgLog.i(TAG, "Stop overlay requested from drawer")
            stopSelf()
        }
        dr.setFpsCounterListener { enabled ->
            LsfgLog.i(TAG, "fpsCounter=$enabled")
            if (enabled) {
                when {
                    captureSource == CaptureSource.SHIZUKU -> shizukuCapture?.startFpsCounter()
                    captureSource == CaptureSource.ROOT -> rootCapture?.startFpsCounter()
                    else -> capture?.startFpsCounter()
                }
                overlay?.setFpsVisible(true)
            } else {
                capture?.stopFpsCounter()
                shizukuCapture?.stopFpsCounter()
                rootCapture?.stopFpsCounter()
                overlay?.setFpsVisible(false)
            }
        }
        dr.setFrameGraphListener { enabled ->
            LsfgLog.i(TAG, "frameGraph=$enabled")
            if (enabled) {
                when {
                    captureSource == CaptureSource.SHIZUKU -> shizukuCapture?.startFrameGraph()
                    captureSource == CaptureSource.ROOT -> rootCapture?.startFrameGraph()
                    else -> capture?.startFrameGraph()
                }
                overlay?.setFrameGraphVisible(true)
            } else {
                capture?.stopFrameGraph()
                shizukuCapture?.stopFrameGraph()
                rootCapture?.stopFrameGraph()
                overlay?.setFrameGraphVisible(false)
            }
        }
        dr.setInitialFpsCounterState(effectiveFpsCounter)
        dr.setInitialFrameGraphState(initialFrameGraph)
        dr.setLiveParamsListener {
            reinitLsfgContext()
        }
        dr.show()
        drawer = dr
    }

    private fun reinitLsfgContext(width: Int = lastSurfaceW, height: Int = lastSurfaceH) {
        if (shuttingDown) {
            LsfgLog.i(TAG, "reinitLsfgContext skipped — shutting down")
            return
        }
        val cap = capture
        val ov = overlay ?: return
        if (width == 0 || height == 0) {
            LsfgLog.w(TAG, "reinitLsfgContext skipped — no surface yet")
            return
        }
        if (reinitInFlight) {
            pendingReinitW = width
            pendingReinitH = height
            LsfgLog.i(TAG, "reinitLsfgContext queued ${width}x${height} while another pass is running")
            reinitRequested = true
            return
        }
        reinitInFlight = true
        reinitRequested = false
        pendingReinitW = width
        pendingReinitH = height
        val doneLatch = CountDownLatch(1)
        reinitDoneLatch = doneLatch
        Thread {
            try {
            val cacheDir = File(filesDir, "spirv").absolutePath
            var pass = 0
            do {
                reinitRequested = false
                pass++
                val targetW = pendingReinitW.takeIf { it > 0 } ?: width
                val targetH = pendingReinitH.takeIf { it > 0 } ?: height
                pendingReinitW = 0
                pendingReinitH = 0
                val cfg = LsfgPreferences(this).load()
                LsfgLog.i(TAG, "Re-init LSFG context pass=$pass ${targetW}x${targetH} multiplier=${cfg.multiplier} flowScale=${cfg.flowScale} perf=${cfg.performanceMode} hdr=${cfg.hdrMode}")

                if (lsfgContextActive) {
                    runCatching { cap?.pauseLsfgInput() }
                        .onFailure { LsfgLog.w(TAG, "pauseLsfgInput failed", it) }
                    runCatching { shizukuCapture?.pauseCapture() }
                        .onFailure { LsfgLog.w(TAG, "pause Shizuku capture failed", it) }
                    runCatching { rootCapture?.pauseCapture() }
                        .onFailure { LsfgLog.w(TAG, "pause Root capture failed", it) }
                    runCatching { NativeBridge.destroyContext() }
                    lsfgContextActive = false
                }
                val pacing = PacingDefaults.forPreset(
                    cfg.pacingPreset,
                    PacingDefaults.Params(cfg.emaAlpha, cfg.outlierRatio, cfg.vsyncSlackMs, cfg.queueDepth),
                )
                val rc = runCatching {
                    NativeBridge.initContext(
                        cacheDir = cacheDir,
                        width = targetW,
                        height = targetH,
                        multiplier = cfg.multiplier,
                        flowScale = cfg.flowScale,
                        performance = cfg.performanceMode,
                        hdr = cfg.hdrMode,
                        antiArtifacts = cfg.antiArtifacts,
                        framegenFp16 = cfg.framegenFp16,
                        npuPostProcessing = cfg.npuPostProcessingEnabled,
                        npuPreset = cfg.npuPostProcessingPreset.nativeValue,
                        npuUpscaleFactor = cfg.npuUpscaleFactor,
                        npuAmount = cfg.npuAmount,
                        npuRadius = cfg.npuRadius,
                        npuThreshold = cfg.npuThreshold,
                        npuFp16 = cfg.npuFp16,
                        cpuPostProcessing = cfg.cpuPostProcessingEnabled,
                        cpuPreset = cfg.cpuPostProcessingPreset.nativeValue,
                        cpuStrength = cfg.cpuStrength,
                        cpuSaturation = cfg.cpuSaturation,
                        cpuVibrance = cfg.cpuVibrance,
                        cpuVignette = cfg.cpuVignette,
                        gpuPostProcessing = cfg.gpuPostProcessingEnabled,
                        gpuStage = cfg.gpuPostProcessingStage.nativeValue,
                        gpuMethod = cfg.gpuPostProcessingMethod.nativeValue,
                        gpuUpscaleFactor = cfg.gpuUpscaleFactor,
                        gpuSharpness = cfg.gpuSharpness,
                        gpuStrength = cfg.gpuStrength,
                        targetFpsCap = cfg.targetFpsCap,
                        emaAlpha = pacing.emaAlpha,
                        outlierRatio = pacing.outlierRatio,
                        vsyncSlackMs = pacing.vsyncSlackMs,
                        queueDepth = pacing.queueDepth,
                    )
                }.getOrElse { -1 }
                if (rc == 0 || rc > 0) {
                    lsfgContextActive = true
                    val surface = lastSurface
                    if (surface != null) {
                        runCatching { NativeBridge.setOutputSurface(surface, targetW, targetH) }
                            .onFailure { LsfgLog.w(TAG, "setOutputSurface (re-init) failed", it) }
                    } else {
                        LsfgLog.w(TAG, "reinit: no cached surface to re-attach")
                    }
                    if (rc == 0) {
                        activeRenderW = targetW
                        activeRenderH = targetH
                        cap?.setLsfgMode(targetW, targetH)
                        cap?.setLsfgNativeInputEnabled(true)
                        val reinitTarget = targetPkgPending ?: LsfgPreferences(this).load().targetPackage
                        startShizukuVideo(shizukuCapture, reinitTarget, targetW, targetH, cfg)
                        startRootVideo(rootCapture, reinitTarget, targetW, targetH, cfg)
                        mainHandler.post {
                            ov.updateStatus("LSFG: ${lastSurfaceW}×${lastSurfaceH} ×${cfg.multiplier} flow=${"%.2f".format(cfg.flowScale)}")
                        }
                    } else {
                        LsfgLog.w(TAG, "reinit rc=$rc — framegen disabled, staying in mirror mode")
                        activeRenderW = 0
                        activeRenderH = 0
                        if (surface != null) cap?.setSurface(surface, targetW, targetH)
                        val reinitTarget = targetPkgPending ?: LsfgPreferences(this).load().targetPackage
                        startShizukuVideo(shizukuCapture, reinitTarget, targetW, targetH, cfg)
                        startRootVideo(rootCapture, reinitTarget, targetW, targetH, cfg)
                        mainHandler.post {
                            if ((shizukuCapture != null || rootCapture != null) && cap != null) {
                                ov.updateStatus("LSFG: privileged capture unavailable for mirror fallback (frame-gen unavailable)")
                            } else if (cap != null) {
                                ov.updateStatus("LSFG: mirror ${width}×${height} (GPU lacks required Vulkan ext)")
                            } else {
                                ov.updateStatus("LSFG: frame-gen unavailable (init rc=$rc)")
                            }
                        }
                    }
                } else {
                    LsfgLog.w(TAG, "reinit failed rc=$rc")
                    activeRenderW = 0
                    activeRenderH = 0
                }
            } while (reinitRequested)
            } finally {
                reinitInFlight = false
                doneLatch.countDown()
            }
        }.start()
    }

    private fun maybeStartBenchmark() {
        if (!benchmarkRequested || benchmarkStarted) return
        if (shuttingDown) return
        benchmarkStarted = true
        LsfgLog.i(TAG, "starting BenchmarkController")
        startBenchmarkProgressPoller()
        BenchmarkController.start(applicationContext, object : BenchmarkController.Hooks {
            override fun requestReinit() {
                mainHandler.post { reinitLsfgContext() }
            }
            override fun activeRenderWidth(): Int = activeRenderW
            override fun activeRenderHeight(): Int = activeRenderH
            override fun targetPackage(): String? =
                LsfgPreferences(this@LsfgForegroundService).load().targetPackage
            override fun vsyncPeriodNs(): Long {
                val hz = runCatching {
                    val wm = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay.refreshRate
                }.getOrNull() ?: return 0L
                if (hz <= 0f) return 0L
                return (1_000_000_000.0 / hz).toLong()
            }
            override fun onCompleted(state: BenchmarkController.State.Completed) {
                LsfgLog.i(TAG, "benchmark completed — report=${state.reportFile.absolutePath}")
                lastBenchmarkReport = state.reportFile
                mainHandler.post {
                    stopBenchmarkProgressPoller()
                    overlay?.setBenchmarkProgressVisible(false)
                    runCatching {
                        val intent = BenchmarkLogWriter.buildShareIntent(
                            this@LsfgForegroundService, state.reportFile,
                        )
                        val chooser = Intent.createChooser(
                            intent, getString(R.string.share_benchmark_report),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(chooser)
                    }.onFailure {
                        LsfgLog.w(TAG, "failed to launch share chooser", it)
                    }
                    stopSelf()
                }
            }
            override fun onFailed(state: BenchmarkController.State.Failed) {
                LsfgLog.w(TAG, "benchmark failed: ${state.message}")
                mainHandler.post {
                    stopBenchmarkProgressPoller()
                    overlay?.setBenchmarkProgressVisible(false)
                    stopSelf()
                }
            }
        })
    }

    private fun startBenchmarkProgressPoller() {
        if (benchmarkProgressPoller != null) return
        val poll = object : Runnable {
            override fun run() {
                val ov = overlay
                val st = BenchmarkController.currentState()
                if (ov == null) {
                    benchmarkProgressPoller = null
                    return
                }
                when (st) {
                    is BenchmarkController.State.Running -> {
                        val elapsed = (System.currentTimeMillis() - st.phaseStartedAtMs)
                            .coerceAtLeast(0L)
                        val phase = when (st.phase) {
                            BenchmarkController.Phase.WARMUP -> getString(R.string.benchmark_phase_warmup)
                            BenchmarkController.Phase.SAMPLING -> getString(R.string.benchmark_phase_sampling)
                        }
                        val label = getString(
                            R.string.benchmark_progress_label,
                            st.runIndex + 1,
                            st.totalRuns,
                            st.precision.label,
                            st.multiplier,
                            phase,
                        )
                        ov.updateBenchmarkProgress(label, elapsed, st.phaseDurationMs)
                        mainHandler.postDelayed(this, 200L)
                    }
                    is BenchmarkController.State.Completed,
                    is BenchmarkController.State.Failed -> {
                        benchmarkProgressPoller = null
                    }
                    BenchmarkController.State.Idle -> {
                        mainHandler.postDelayed(this, 200L)
                    }
                }
            }
        }
        benchmarkProgressPoller = poll
        mainHandler.post(poll)
    }

    private fun stopBenchmarkProgressPoller() {
        val p = benchmarkProgressPoller
        benchmarkProgressPoller = null
        if (p != null) mainHandler.removeCallbacks(p)
    }

    private fun launchTarget(pkg: String) {
        LsfgLog.i(TAG, "launchTarget($pkg)")
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            LsfgLog.e(TAG, "No launch intent for $pkg")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(launch) }
            .onSuccess { LsfgLog.i(TAG, "startActivity($pkg) returned") }
            .onFailure { LsfgLog.e(TAG, "Launching $pkg failed", it) }
    }

    private fun startShizukuMetrics(
        engine: ShizukuCaptureEngine?,
        targetPackage: String?,
        width: Int,
        height: Int,
        cfg: com.lsfg.android.prefs.LsfgConfig,
    ) {
        if (engine == null || targetPackage == null) return
        engine.startMetricsOnly(targetPackage, width, height, maxCaptureFps(cfg))
    }

    private fun startShizukuVideo(
        engine: ShizukuCaptureEngine?,
        targetPackage: String?,
        width: Int,
        height: Int,
        cfg: com.lsfg.android.prefs.LsfgConfig,
    ) {
        if (engine == null || targetPackage == null) return
        engine.startCapture(targetPackage, width, height, maxCaptureFps(cfg))
    }

    private fun startRootVideo(
        engine: RootCaptureEngine?,
        targetPackage: String?,
        width: Int,
        height: Int,
        cfg: com.lsfg.android.prefs.LsfgConfig,
    ) {
        if (engine == null || targetPackage == null) return
        engine.startCapture(targetPackage, width, height, maxCaptureFps(cfg))
    }

    private fun maxCaptureFps(cfg: com.lsfg.android.prefs.LsfgConfig): Int {
        val cap = cfg.targetFpsCap.takeIf { it > 0 }
        val refresh = cfg.vsyncRefreshOverride.hz.takeIf { it > 0 }
            ?: requestedOverlayRefreshHz()
        return (cap ?: refresh ?: 60).coerceIn(15, 120)
    }

    private fun requestedOverlayRefreshHz(): Int? {
        val surfaceW = lastSurfaceW
        if (surfaceW == 0) return null
        return runCatching {
            val wm = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            @Suppress("DEPRECATION")
            wm.defaultDisplay.refreshRate.toInt()
        }.getOrNull()
    }

    private data class ShizukuVideoStart(
        val width: Int,
        val height: Int,
        val cfg: com.lsfg.android.prefs.LsfgConfig,
    )

    private fun ensureChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_session),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, LsfgForegroundService::class.java).setAction(ACTION_STOP)
        val stopPending = android.app.PendingIntent.getService(
            this, 0, stopIntent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_session_title))
            .setContentText(getString(R.string.notif_session_text))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .setContentIntent(stopPending)
            .build()
    }

    companion object {
        private const val TAG = "LsfgFGS"
        private const val CHANNEL_ID = "lsfg_session"
        private const val NOTIF_ID = 1001

        @Volatile
        var lastBenchmarkReport: File? = null

        const val ACTION_START = "com.lsfg.android.action.START_SESSION"
        const val ACTION_STOP = "com.lsfg.android.action.STOP_SESSION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_TARGET_PACKAGE = "target_package"
        const val EXTRA_FPS_COUNTER = "fps_counter"
        const val EXTRA_CAPTURE_SOURCE = "capture_source"
        const val EXTRA_BENCHMARK_REQUESTED = "benchmark_requested"

        fun buildStartIntent(
            ctx: Context,
            resultCode: Int,
            resultData: Intent,
            targetPackage: String?,
            fpsCounter: Boolean,
            captureSource: CaptureSource = CaptureSource.MEDIA_PROJECTION,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_RESULT_CODE, resultCode)
            .putExtra(EXTRA_RESULT_DATA, resultData)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, fpsCounter)
            .putExtra(EXTRA_CAPTURE_SOURCE, captureSource.prefValue)

        fun buildShizukuStartIntent(
            ctx: Context,
            targetPackage: String?,
            fpsCounter: Boolean,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, fpsCounter)
            .putExtra(EXTRA_CAPTURE_SOURCE, CaptureSource.SHIZUKU.prefValue)

        fun buildRootStartIntent(
            ctx: Context,
            targetPackage: String?,
            fpsCounter: Boolean,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, fpsCounter)
            .putExtra(EXTRA_CAPTURE_SOURCE, CaptureSource.ROOT.prefValue)

        fun stop(ctx: Context) {
            ctx.startService(
                Intent(ctx, LsfgForegroundService::class.java).setAction(ACTION_STOP)
            )
        }

        fun buildBenchmarkStartIntent(
            ctx: Context,
            resultCode: Int,
            resultData: Intent,
            targetPackage: String?,
            captureSource: CaptureSource = CaptureSource.MEDIA_PROJECTION,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_RESULT_CODE, resultCode)
            .putExtra(EXTRA_RESULT_DATA, resultData)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, false)
            .putExtra(EXTRA_CAPTURE_SOURCE, captureSource.prefValue)
            .putExtra(EXTRA_BENCHMARK_REQUESTED, true)

        fun buildShizukuBenchmarkStartIntent(
            ctx: Context,
            targetPackage: String?,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, false)
            .putExtra(EXTRA_CAPTURE_SOURCE, CaptureSource.SHIZUKU.prefValue)
            .putExtra(EXTRA_BENCHMARK_REQUESTED, true)

        fun buildRootBenchmarkStartIntent(
            ctx: Context,
            targetPackage: String?,
        ): Intent = Intent(ctx, LsfgForegroundService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            .putExtra(EXTRA_FPS_COUNTER, false)
            .putExtra(EXTRA_CAPTURE_SOURCE, CaptureSource.ROOT.prefValue)
            .putExtra(EXTRA_BENCHMARK_REQUESTED, true)
    }
}
