package com.kudaprabowo.UmaTrain

import android.app.*
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.util.Log
import android.view.*
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class ScreenshotService : Service() {

    companion object {
        private const val TAG = "ScreenshotService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "screenshot_channel"
        private const val DRAG_THRESHOLD = 25f
        private const val CLOSE_THRESHOLD_PX = 150 // Within 150px from bottom center

        const val ACTION_STOP_SERVICE = "stop_service"
        const val ACTION_TAKE_SCREENSHOT = "take_screenshot"
    }

    // Media Projection
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    // UI & Overlay
    private var windowManager: WindowManager? = null
    private lateinit var overlayContainer: ConstraintLayout
    private lateinit var buttonGroup: View
    private lateinit var minimizedBubble: TextView
    private lateinit var windowParams: WindowManager.LayoutParams
    private var closeIndicatorView: View? = null
    private var closeIndicatorParams: WindowManager.LayoutParams? = null
    private var isCloseIndicatorShown = false

    // State
    private var isExpanded = false // Start minimized
    private var isDragging = false
    private var shouldKeepRunning = true
    private val handler = Handler(Looper.getMainLooper())
    private val isProcessingScreenshot = AtomicBoolean(false)

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        Log.d(TAG, "ScreenshotService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: ${intent?.action}")

        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                shouldKeepRunning = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TAKE_SCREENSHOT -> {
                takeScreenshot()
                return START_STICKY
            }
        }

        startForeground(NOTIFICATION_ID, createPlaceholderNotification())

        val mediaProjectionData = intent?.getParcelableExtra<Intent>("media_projection_result")
        if (mediaProjectionData != null && mediaProjection == null) {
            try {
                initializeMediaProjection(mediaProjectionData)
                setupVirtualDisplay()
                if (checkOverlayPermission()) {
                    showOverlay()
                    updateNotification(createActiveNotification())
                } else {
                    showToast("Overlay permission denied")
                    stopSelf()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start media projection", e)
                stopSelf()
            }
        } else if (mediaProjection == null) {
            handler.postDelayed({ stopSelf() }, 2000)
        }

        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy, shouldKeepRunning: $shouldKeepRunning")
        handler.removeCallbacksAndMessages(null)
        if (!shouldKeepRunning) {
            cleanup()
        }
        super.onDestroy()
    }

    // =======================================================================
    // MEDIA PROJECTION SETUP
    // =======================================================================

    private fun initializeMediaProjection(mediaProjectionData: Intent) {
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(Activity.RESULT_OK, mediaProjectionData)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.d(TAG, "MediaProjection was stopped")
                if (shouldKeepRunning) {
                    showToast("Screen capture permission revoked")
                    sendStopBroadcast()
                }
            }
        }, handler)
    }

    private fun setupVirtualDisplay() {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader?.close()
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        imageReader?.setOnImageAvailableListener({ reader ->
            Log.d(TAG, "New image available")
        }, handler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenCapture",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        ) ?: throw IllegalStateException("Failed to create virtual display")

        Log.d(TAG, "VirtualDisplay setup completed")
    }

    private fun checkMediaProjection(): Boolean {
        return mediaProjection != null && virtualDisplay != null
    }

    // =======================================================================
    // OVERLAY MANAGEMENT
    // =======================================================================

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val inflater = getSystemService(LAYOUT_INFLATER_SERVICE) as LayoutInflater
        overlayContainer = inflater.inflate(R.layout.overlay_layout, null) as ConstraintLayout
        buttonGroup = overlayContainer.findViewById(R.id.buttonGroup)
        minimizedBubble = overlayContainer.findViewById(R.id.minimizedBubble)


        createWindowParams()
        setupButtonListeners()
        setupDragListener()

        minimizeOverlay() // Start minimized

        try {
            windowManager?.addView(overlayContainer, windowParams)
            Log.d(TAG, "Overlay added to window manager")
        } catch (e: Exception) {
            Log.e(TAG, "Error showing overlay", e)
            showToast("Overlay error: ${e.message}")
            stopSelf()
        }
    }

    private fun createWindowParams() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val displayMetrics = resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            x = screenWidth - 200 // Start near right
            y = screenHeight / 2 // Middle vertically
        }
    }

    private fun setupButtonListeners() {
        overlayContainer.findViewById<Button>(R.id.screenshot_button).setOnClickListener {
            Log.d(TAG, "Screenshot button clicked")
            takeScreenshot()
        }

//        overlayContainer.findViewById<Button>(R.id.close_button).setOnClickListener {
//            Log.d(TAG, "Close button clicked")
//            sendStopBroadcast()
//        }

        overlayContainer.findViewById<Button>(R.id.minimize_button).setOnClickListener {
            toggleMinimize()
        }

        minimizedBubble.setOnClickListener {
            expandOverlay()
        }
    }

    private fun setupDragListener() {
        val touchListener = createDragTouchListener()
        buttonGroup.setOnTouchListener(touchListener)
        minimizedBubble.setOnTouchListener(touchListener)
    }

    private fun createDragTouchListener(): View.OnTouchListener {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        return View.OnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = windowParams.x
                    initialY = windowParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    v.parent?.requestDisallowInterceptTouchEvent(true)

                    // ✅ Show close indicator when drag starts
                    showCloseIndicator()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY

                    if (!isDragging && (dx * dx + dy * dy > DRAG_THRESHOLD * DRAG_THRESHOLD)) {
                        isDragging = true
                    }

                    if (isDragging) {
                        windowParams.x = (initialX + dx).toInt()
                        windowParams.y = (initialY + dy).toInt()
                        windowManager?.updateViewLayout(overlayContainer, windowParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    // ✅ Hide close indicator after release
                    hideCloseIndicator()

                    if (isDragging) {
                        val displayMetrics = resources.displayMetrics
                        val screenWidth = displayMetrics.widthPixels
                        val screenHeight = displayMetrics.heightPixels
                        val viewWidth = getCurrentViewWidth()
                        val viewHeight = getCurrentViewHeight()

                        val centerX = windowParams.x + (viewWidth / 2)
                        val centerY = windowParams.y + (viewHeight / 2)

                        // Define drop zone: middle-bottom
                        val dropZoneTop = screenHeight - 350
                        val dropZoneLeft = (screenWidth / 2) - 90
                        val dropZoneRight = (screenWidth / 2) + 90

                        if (centerY >= dropZoneTop && centerX in dropZoneLeft..dropZoneRight) {
                            showToast("Closing service...")
                            sendStopBroadcast()
                            return@OnTouchListener true
                        }

                        // Otherwise, snap to nearest edge
                        snapToNearestEdge(viewWidth, viewHeight, screenWidth, screenHeight)
                        isDragging = false
                    } else {
                        v.performClick()
                    }
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }

                else -> false
            }
        }
    }

    private fun getCurrentViewWidth(): Int =
        if (isExpanded) buttonGroup.width else minimizedBubble.width

    private fun getCurrentViewHeight(): Int =
        if (isExpanded) buttonGroup.height else minimizedBubble.height

    private fun snapToNearestEdge(viewWidth: Int, viewHeight: Int, screenWidth: Int, screenHeight: Int) {
        val centerX = windowParams.x + (viewWidth / 2)
        val centerY = windowParams.y + (viewHeight / 2)

        val threshold = 80 // Pixels from edge to trigger snap

        when {
            // Snap to left
            centerX < threshold -> {
                windowParams.x = 0
            }
            // Snap to right
            centerX > screenWidth - threshold -> {
                windowParams.x = screenWidth - viewWidth
            }
            else -> {
                windowParams.x = windowParams.x.coerceIn(0, screenWidth - viewWidth)
            }
        }

        when {
            // Snap to top
            centerY < threshold -> {
                windowParams.y = 0
            }
            // Snap to bottom
            centerY > screenHeight - threshold -> {
                windowParams.y = screenHeight - viewHeight
            }
            else -> {
                windowParams.y = windowParams.y.coerceIn(0, screenHeight - viewHeight)
            }
        }

        windowManager?.updateViewLayout(overlayContainer, windowParams)
    }

    private fun showCloseIndicator() {
        if (isCloseIndicatorShown) return

        try {
            val inflater = getSystemService(LAYOUT_INFLATER_SERVICE) as LayoutInflater
            closeIndicatorView = inflater.inflate(R.layout.layout_close_indicator, null)

            closeIndicatorParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, // ← Prevent interaction
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.START or Gravity.TOP
            }

            windowManager?.addView(closeIndicatorView, closeIndicatorParams)
            isCloseIndicatorShown = true
            Log.d(TAG, "Close indicator shown")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show close indicator", e)
        }
    }

    private fun hideCloseIndicator() {
        if (isCloseIndicatorShown && closeIndicatorView != null) {
            try {
                windowManager?.removeView(closeIndicatorView)
                isCloseIndicatorShown = false
                closeIndicatorView = null
                Log.d(TAG, "Close indicator hidden")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to remove close indicator", e)
            }
        }
    }

    private fun toggleMinimize() {
        if (isExpanded) minimizeOverlay() else expandOverlay()
    }

    private fun minimizeOverlay() {
        buttonGroup.visibility = View.GONE
        minimizedBubble.visibility = View.VISIBLE
        isExpanded = false
        Log.d(TAG, "Overlay minimized")
    }

    private fun expandOverlay() {
        buttonGroup.visibility = View.VISIBLE
        minimizedBubble.visibility = View.GONE
        isExpanded = true
        Log.d(TAG, "Overlay expanded")
    }

    // =======================================================================
    // SCREENSHOT CAPTURE & PROCESSING
    // =======================================================================

    private fun takeScreenshot() {
        Log.d(TAG, "takeScreenshot called, isProcessing: ${isProcessingScreenshot.get()}")
        if (!checkMediaProjection()) {
            showToast("Screen capture not available.")
            return
        }

        if (isProcessingScreenshot.getAndSet(true)) return

        handler.post {
            try {
                val image = imageReader?.acquireLatestImage() ?: run {
                    Log.w(TAG, "acquireLatestImage returned null")
                    isProcessingScreenshot.set(false)
                    return@post
                }

                Log.d(TAG, "Image acquired: ${image.width}x${image.height}")
                processCapturedImage(image)
            } catch (e: Exception) {
                Log.e(TAG, "Error capturing screenshot", e)
                showToast("Capture error: ${e.message}")
                isProcessingScreenshot.set(false)
                resetVirtualDisplay()
            }
        }
    }

    private fun processCapturedImage(image: Image) {
        try {
            val width = image.width
            val height = image.height
            val buffer = image.planes[0].buffer
            val pixelStride = image.planes[0].pixelStride
            val rowStride = image.planes[0].rowStride
            val rowPadding = rowStride - pixelStride * width

            val bitmap = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            val croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, width, height)

            val region = Rect(190, 400, 800, 480)
            performTextRecognition(croppedBitmap, region)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing image", e)
            showToast("Processing error: ${e.message}")
        } finally {
            image.close()
            isProcessingScreenshot.set(false)
        }
    }

    private fun performTextRecognition(bitmap: Bitmap, region: Rect) {
        Log.d(TAG, "Performing OCR on region: $region")
        val ocrHelper = TextRecognitionHelper()
        ocrHelper.recognizeTextFromRegion(bitmap, region) { texts ->
            val ocrText = texts.joinToString(" ").trim()
            Log.d(TAG, "OCR Result: '$ocrText'")
            launchResultActivity(ocrText)
        }
    }

    private fun launchResultActivity(ocrText: String) {
        val intent = Intent(this, ResultActivity::class.java).apply {
            putExtra("ocr_result", ocrText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        try {
            startActivity(intent)
            Log.d(TAG, "ResultActivity launched")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch ResultActivity", e)
        }
    }

    private fun resetVirtualDisplay() {
        handler.postDelayed({
            try {
                virtualDisplay?.release()
                imageReader?.close()
                setupVirtualDisplay()
                Log.d(TAG, "Virtual display reset")
            } catch (e: Exception) {
                Log.e(TAG, "Reset failed", e)
            }
        }, 500)
    }

    // =======================================================================
    // NOTIFICATIONS
    // =======================================================================

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screenshot Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Notifications for screenshot service" }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun createPlaceholderNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Starting Screenshot Service...")
            .setContentText("Preparing screen capture")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createActiveNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screenshot Service Active")
            .setContentText("Tap to take screenshots")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(notification: Notification) {
        stopForeground(STOP_FOREGROUND_DETACH)
        startForeground(NOTIFICATION_ID, notification)
    }

    // =======================================================================
    // HELPERS & CLEANUP
    // =======================================================================

    private fun checkOverlayPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun sendStopBroadcast() {
        Intent(this, ScreenshotService::class.java).apply {
            action = ACTION_STOP_SERVICE
            startService(this)
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun cleanup() {
        Log.d(TAG, "Cleaning up resources")
        try {
            windowManager?.removeViewImmediate(overlayContainer)
        } catch (e: Exception) {
            Log.e(TAG, "Error removing overlay", e)
        }
        hideCloseIndicator() // ✅ Ensure indicator is removed
        virtualDisplay?.release()
        mediaProjection?.stop()
        imageReader?.close()
        windowManager = null
    }
}