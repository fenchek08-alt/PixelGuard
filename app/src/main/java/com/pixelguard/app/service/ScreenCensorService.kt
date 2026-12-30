package com.pixelguard.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.pixelguard.app.MainActivity
import com.pixelguard.app.data.SettingsRepository
import com.pixelguard.app.detector.BodyPartDetector
import com.pixelguard.app.detector.BoxTracker
import com.pixelguard.app.detector.HybridDetector
import com.pixelguard.app.detector.MlKitPoseDetector
import com.pixelguard.app.detector.OnnxNudeNetDetector
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.DetectorEngine
import com.pixelguard.app.overlay.CensorOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class ServiceRuntimeState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val activeEngine: String = "",
    val detectedCount: Int = 0
)

class ScreenCensorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var settingsRepo: SettingsRepository
    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: CensorOverlayView

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var onnxDetector: OnnxNudeNetDetector? = null
    private var mlKitDetector: MlKitPoseDetector? = null
    private var hybridDetector: HybridDetector? = null
    private val boxTracker = BoxTracker()

    private var screenWidth = 1080
    private var screenHeight = 1920
    private var captureWidth = 540
    private var captureHeight = 960
    private var screenDensity = 320

    private var scanJob: Job? = null
    private var predictJob: Job? = null
    private var currentBoxes: List<CensorBox> = emptyList()
    private var lastFrameSignature: IntArray? = null
    private var lastCleanScanTimeMs = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        captureWidth = (screenWidth / 2).coerceIn(480, 720)
        captureHeight = ((captureWidth.toFloat() / screenWidth) * screenHeight).toInt().coerceAtLeast(640)

        overlayView = CensorOverlayView(applicationContext)
        attachOverlayWindow()

        onnxDetector = OnnxNudeNetDetector(applicationContext, settingsRepo.getOnnxModelFile())
        mlKitDetector = MlKitPoseDetector()
        hybridDetector = HybridDetector(onnxDetector, mlKitDetector!!)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_PAUSE -> {
                val nextPaused = !_state.value.isPaused
                _state.value = _state.value.copy(isPaused = nextPaused)
                if (nextPaused) {
                    boxTracker.clear()
                    currentBoxes = emptyList()
                    mainHandler.post { overlayView.clearOverlay() }
                }
                updateNotification()
                return START_STICKY
            }

            ACTION_RELOAD_MODEL -> {
                serviceScope.launch {
                    onnxDetector?.close()
                    val reloaded = OnnxNudeNetDetector(applicationContext, settingsRepo.getOnnxModelFile())
                    onnxDetector = reloaded
                    hybridDetector = HybridDetector(reloaded, mlKitDetector!!)
                }
                return START_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat()
                startProjection(resultCode, data)
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mgr.getMediaProjection(resultCode, data)?.apply {
            registerCallback(projectionCallback, mainHandler)
        }

        imageReader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "PixelGuardCapture",
            captureWidth,
            captureHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            mainHandler
        )

        _state.value = ServiceRuntimeState(
            isRunning = true,
            isPaused = false,
            activeEngine = selectDetector().name,
            detectedCount = 0
        )

        startScanLoop()
        startPredictionLoop()
    }

    private fun selectDetector(): BodyPartDetector {
        val engine = settingsRepo.settings.value.engine
        val onnx = onnxDetector
        val mlkit = mlKitDetector!!
        val hybrid = hybridDetector!!
        return when (engine) {
            DetectorEngine.HYBRID -> hybrid
            DetectorEngine.NUDENET_ONNX -> if (onnx != null && onnx.isReady) onnx else mlkit
            DetectorEngine.MLKIT_BUILTIN -> mlkit
        }
    }

    /**
     * Smoothly extrapolates tracked box positions between full scans during video playback.
     */
    private fun startPredictionLoop() {
        predictJob?.cancel()
        predictJob = serviceScope.launch {
            while (isActive) {
                val settings = settingsRepo.settings.value
                if (settings.videoMode && !_state.value.isPaused && currentBoxes.isNotEmpty()) {
                    val predicted = boxTracker.predict(
                        nowMs = System.currentTimeMillis(),
                        maxWidth = captureWidth.toFloat(),
                        maxHeight = captureHeight.toFloat()
                    )
                    if (predicted.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            overlayView.updateBoxesOnly(predicted)
                        }
                    }
                    delay(40L)
                } else {
                    delay(150L)
                }
            }
        }
    }

    private fun startScanLoop() {
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            while (isActive) {
                val settings = settingsRepo.settings.value
                if (_state.value.isPaused) {
                    delay(300L)
                    continue
                }

                val loopDelay = if (settings.videoMode) {
                    settings.scanIntervalMs.coerceAtMost(95L)
                } else {
                    settings.scanIntervalMs
                }

                val now = System.currentTimeMillis()
                val hasActiveBoxes = currentBoxes.isNotEmpty()

                val probeBitmap = captureLatestBitmap()
                if (probeBitmap == null) {
                    delay(loopDelay)
                    continue
                }

                val refreshIntervalMs = if (settings.videoMode) 260L else 900L
                val shouldRescan = if (!hasActiveBoxes) {
                    true
                } else {
                    val motionOutsideBoxes = hasMotionOutsideBoxes(probeBitmap, currentBoxes)
                    val periodicRefresh = (now - lastCleanScanTimeMs) > refreshIntervalMs
                    motionOutsideBoxes || periodicRefresh
                }

                if (!shouldRescan) {
                    probeBitmap.recycle()
                    delay(loopDelay)
                    continue
                }

                val cleanBitmap = if (hasActiveBoxes) {
                    probeBitmap.recycle()
                    withContext(Dispatchers.Main) {
                        overlayView.visibility = View.INVISIBLE
                    }
                    delay(24L) // Minimal hide window for compositor flush
                    captureLatestBitmap()
                } else {
                    probeBitmap
                }

                if (cleanBitmap == null) {
                    withContext(Dispatchers.Main) {
                        overlayView.visibility = View.VISIBLE
                    }
                    delay(loopDelay)
                    continue
                }

                val scanTime = System.currentTimeMillis()
                lastCleanScanTimeMs = scanTime
                lastFrameSignature = computeSignature(cleanBitmap, currentBoxes)

                val detector = selectDetector()
                val rawDetected = detector.detect(cleanBitmap, settings)
                val tracked = boxTracker.update(
                    detections = rawDetected,
                    nowMs = scanTime,
                    videoMode = settings.videoMode,
                    mergeNearby = settings.mergeNearbyBoxes
                )
                currentBoxes = tracked

                val scaleX = screenWidth.toFloat() / cleanBitmap.width.toFloat()
                val scaleY = screenHeight.toFloat() / cleanBitmap.height.toFloat()

                withContext(Dispatchers.Main) {
                    overlayView.updateOverlay(
                        newBoxes = tracked,
                        frameBitmap = cleanBitmap,
                        bitmapToScreenScaleX = scaleX,
                        bitmapToScreenScaleY = scaleY,
                        newSettings = settings
                    )
                    overlayView.visibility = View.VISIBLE
                }

                cleanBitmap.recycle()

                _state.value = _state.value.copy(
                    activeEngine = detector.name,
                    detectedCount = tracked.size
                )

                delay(loopDelay)
            }
        }
    }

    private fun captureLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        var image: Image? = null
        return try {
            image = reader.acquireLatestImage() ?: return null
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * captureWidth

            val rawBitmap = Bitmap.createBitmap(
                captureWidth + rowPadding / pixelStride,
                captureHeight,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)

            if (rowPadding == 0) {
                rawBitmap
            } else {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, captureWidth, captureHeight)
                rawBitmap.recycle()
                cropped
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                image?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun computeSignature(bitmap: Bitmap, boxes: List<CensorBox>): IntArray {
        val grid = 12
        val sig = IntArray(grid * grid)
        val stepX = bitmap.width / grid
        val stepY = bitmap.height / grid
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                val px = (gx * stepX + stepX / 2).coerceIn(0, bitmap.width - 1)
                val py = (gy * stepY + stepY / 2).coerceIn(0, bitmap.height - 1)
                val insideBox = boxes.any { it.rect.contains(px.toFloat(), py.toFloat()) }
                sig[gy * grid + gx] = if (insideBox) -1 else bitmap.getPixel(px, py)
            }
        }
        return sig
    }

    private fun hasMotionOutsideBoxes(bitmap: Bitmap, boxes: List<CensorBox>): Boolean {
        val prev = lastFrameSignature ?: return true
        val curr = computeSignature(bitmap, boxes)
        var diffCount = 0
        var validCount = 0
        for (i in curr.indices) {
            if (prev[i] == -1 || curr[i] == -1) continue
            validCount++
            val dr = abs(((prev[i] shr 16) and 0xFF) - ((curr[i] shr 16) and 0xFF))
            val dg = abs(((prev[i] shr 8) and 0xFF) - ((curr[i] shr 8) and 0xFF))
            val db = abs((prev[i] and 0xFF) - (curr[i] and 0xFF))
            if (dr + dg + db > 40) diffCount++
        }
        if (validCount == 0) return false
        return diffCount >= (validCount * 0.06f).toInt().coerceAtLeast(2)
    }

    private fun attachOverlayWindow() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager.addView(overlayView, params)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PixelGuard Защита экрана",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCensorService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenCensorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val isPaused = _state.value.isPaused
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PixelGuard активен")
            .setContentText(if (isPaused) "На паузе" else "Пикселизация поверх приложений и видео")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                if (isPaused) "Возобновить" else "Пауза",
                pauseIntent
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Стоп", stopIntent)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    override fun onDestroy() {
        super.onDestroy()
        scanJob?.cancel()
        predictJob?.cancel()
        serviceScope.cancel()
        boxTracker.clear()
        _state.value = ServiceRuntimeState(isRunning = false)

        try {
            windowManager.removeView(overlayView)
        } catch (_: Exception) {
        }
        try {
            virtualDisplay?.release()
            imageReader?.close()
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        onnxDetector?.close()
        mlKitDetector?.close()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.pixelguard.app.START"
        const val ACTION_STOP = "com.pixelguard.app.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.pixelguard.app.TOGGLE_PAUSE"
        const val ACTION_RELOAD_MODEL = "com.pixelguard.app.RELOAD_MODEL"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "pixelguard_channel"
        private const val NOTIFICATION_ID = 1001

        private val _state = MutableStateFlow(ServiceRuntimeState())
        val state: StateFlow<ServiceRuntimeState> = _state.asStateFlow()
    }
}
