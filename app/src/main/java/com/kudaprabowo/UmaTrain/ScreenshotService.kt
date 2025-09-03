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
        const val ACTION_STOP_SERVICE = "stop_service"
        const val ACTION_TAKE_SCREENSHOT = "take_screenshot"
    }

    // Media projection components
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    // UI components
    private var windowManager: WindowManager? = null
    private lateinit var overlayContainer: ConstraintLayout
    private lateinit var buttonGroup: View
    private lateinit var minimizedBubble: TextView

    // State management
    private var isExpanded = true
    private lateinit var windowParams: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())
    private var isDragging = false
    private var shouldKeepRunning = true
    private val isProcessingScreenshot = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        Log.d(TAG, "ScreenshotService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand with action: ${intent?.action}")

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

    // region Initialization Methods
    private fun initializeMediaProjection(mediaProjectionData: Intent) {
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(Activity.RESULT_OK, mediaProjectionData)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.d(TAG, "MediaProjection was stopped")
                if (shouldKeepRunning) {
                    showToast("Screen capture permission was revoked")
                    val stopIntent = Intent(this@ScreenshotService, ScreenshotService::class.java)
                    stopIntent.action = ACTION_STOP_SERVICE
                    startService(stopIntent)
                }
            }
        }, handler)
    }

    private fun setupVirtualDisplay() {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        // Close previous imageReader if exists
        imageReader?.close()

        // Create new ImageReader with maximum images to avoid blocking
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)

        // Set up ImageReader listener
        imageReader?.setOnImageAvailableListener({ reader ->
            // This will be called when a new image is available
            Log.d(TAG, "New image available in ImageReader")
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

    private fun checkOverlayPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun checkMediaProjection(): Boolean {
        val isValid = mediaProjection != null && virtualDisplay != null
        if (!isValid) {
            Log.w(TAG, "MediaProjection check failed: mediaProjection=${mediaProjection != null}, virtualDisplay=${virtualDisplay != null}")
        }
        return isValid
    }
    // endregion

    // region Overlay Management
    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val inflater = getSystemService(LAYOUT_INFLATER_SERVICE) as LayoutInflater

        overlayContainer = inflater.inflate(R.layout.overlay_layout, null) as ConstraintLayout
        buttonGroup = overlayContainer.findViewById(R.id.buttonGroup)
        minimizedBubble = overlayContainer.findViewById(R.id.minimizedBubble)

        createWindowParams()
        setupButtonListeners()
        setupDragListener()

        try {
            windowManager?.addView(overlayContainer, windowParams)
            Log.d(TAG, "Overlay displayed successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error showing overlay", e)
            showToast("Overlay error: ${e.message}")
            stopSelf()
        }
    }

    private fun createWindowParams(): WindowManager.LayoutParams {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            // ✅ Keep NOT_FOCUSABLE to allow nav buttons to work
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or  // ← This is key
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START

            val displayMetrics = resources.displayMetrics
            val screenWidth = displayMetrics.widthPixels

            x = screenWidth
            y = 640 // Distance from top

        }.also { windowParams = it }
    }

    private fun setupButtonListeners() {
        overlayContainer.findViewById<Button>(R.id.screenshot_button).setOnClickListener {
            Log.d(TAG, "Screenshot button clicked")
            takeScreenshot()
        }

        overlayContainer.findViewById<Button>(R.id.close_button).setOnClickListener {
            Log.d(TAG, "Close button clicked")
            val stopIntent = Intent(this@ScreenshotService, ScreenshotService::class.java)
            stopIntent.action = ACTION_STOP_SERVICE
            startService(stopIntent)
        }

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
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY

                    if (!isDragging && (dx * dx + dy * dy > DRAG_THRESHOLD)) {
                        isDragging = true
                    }

                    if (isDragging) {
                        windowParams.x = initialX + dx.toInt()
                        windowParams.y = initialY + dy.toInt()
                        windowManager?.updateViewLayout(overlayContainer, windowParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        snapToEdge()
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

    private fun snapToEdge() {
        val displayMetrics = resources.displayMetrics
        val viewWidth = if (isExpanded) buttonGroup.width else minimizedBubble.width
        val centerX = windowParams.x + (viewWidth / 2)

        windowParams.x = if (centerX < displayMetrics.widthPixels / 2) {
            0 // Left edge
        } else {
            displayMetrics.widthPixels - viewWidth // Right edge
        }

        windowManager?.updateViewLayout(overlayContainer, windowParams)
    }

    private fun toggleMinimize() {
        if (isExpanded) {
            minimizeOverlay()
        } else {
            expandOverlay()
        }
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
    // endregion

    // region Screenshot Capture - UPDATED FOR ROBUSTNESS
    private fun takeScreenshot() {
        Log.d(TAG, "takeScreenshot called, isProcessing: ${isProcessingScreenshot.get()}")

        if (!checkMediaProjection()) {
            showToast("Screen capture not available. Please restart the app.")
            return
        }

        if (isProcessingScreenshot.get()) {
            Log.d(TAG, "Already processing a screenshot, skipping")
            return
        }

        isProcessingScreenshot.set(true)

        handler.post {
            try {
                // Get the latest image from ImageReader
                val image = imageReader?.acquireLatestImage()
                if (image == null) {
                    Log.w(TAG, "Failed to acquire latest image - null returned")
                    showToast("Failed to capture screen")
                    isProcessingScreenshot.set(false)
                    return@post
                }

                Log.d(TAG, "Image acquired successfully: ${image.width}x${image.height}")
                processCapturedImage(image)
            } catch (e: Exception) {
                Log.e(TAG, "Error capturing screenshot", e)
                showToast("Error: ${e.message}")
                isProcessingScreenshot.set(false)

                // Try to reset the virtual display if there's an error
                resetVirtualDisplay()
            }
        }
    }

    private fun processCapturedImage(image: Image) {
        try {
            val width = image.width
            val height = image.height
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * width

            val bitmap = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)

            val fullBitmap = Bitmap.createBitmap(bitmap, 0, 0, width, height)
            val region = Rect(190, 400, 800, 480)

            // Create debug bitmap with red border
//            val debugBitmap = createDebugBitmap(fullBitmap, region)
//            saveDebugBitmap(debugBitmap, "DEBUG_OCR_REGION_${System.currentTimeMillis()}.png")

            // Run OCR on the region
            performTextRecognition(fullBitmap, region)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing image", e)
            showToast("Error processing image: ${e.message}")
        } finally {
            image.close()
            isProcessingScreenshot.set(false)
            Log.d(TAG, "Image processing completed")
        }
    }

    private fun createDebugBitmap(original: Bitmap, region: Rect): Bitmap {
        val debugBitmap = original.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = android.graphics.Canvas(debugBitmap)
        val paint = android.graphics.Paint().apply {
            color = android.graphics.Color.RED
            strokeWidth = 8f
            style = android.graphics.Paint.Style.STROKE
        }
        canvas.drawRect(region, paint)
        return debugBitmap
    }

    private fun performTextRecognition(bitmap: Bitmap, region: Rect) {
        Log.d(TAG, "Starting text recognition on region: $region")

        val ocrHelper = TextRecognitionHelper()
        ocrHelper.recognizeTextFromRegion(bitmap, region) { texts ->
            val ocrText = texts.joinToString(" ").trim()
            Log.d(TAG, "OCR Result: '$ocrText'")

            // Add your matching logic here and log the results
            if (ocrText.isNotEmpty()) {
                Log.d(TAG, "OCR found text: $ocrText")
                // Add your matching logic here
            } else {
                Log.d(TAG, "OCR found no text in the specified region")
            }

            launchResultActivity(ocrText)
        }
    }
    private fun launchResultActivity(ocrText: String) {
        Log.d(TAG, "Launching ResultActivity with text: $ocrText")

        val intent = Intent(this, ResultActivity::class.java).apply {
            putExtra("ocr_result", ocrText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        try {
            startActivity(intent)
            Log.d(TAG, "ResultActivity started successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start ResultActivity", e)
        }
    }

    private fun resetVirtualDisplay() {
        Log.d(TAG, "Resetting virtual display")
        handler.postDelayed({
            try {
                virtualDisplay?.release()
                imageReader?.close()
                setupVirtualDisplay()
                Log.d(TAG, "Virtual display reset successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Error resetting virtual display", e)
            }
        }, 500)
    }
    // endregion

    // region File Operations
    private fun saveDebugBitmap(bitmap: Bitmap, fileName: String) {
        try {
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            val debugDir = File(dir, "Debug").apply { mkdirs() }

            val file = File(debugDir, fileName)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            Log.d(TAG, "Debug bitmap saved: ${file.absolutePath}")

            sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE).apply {
                data = Uri.fromFile(file)
            })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save debug bitmap", e)
        }
    }
    // endregion

    // region Notification Management
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screenshot Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifications for screenshot service"
            }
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
            .setContentText("Tap buttons to take screenshots")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(notification: Notification) {
        stopForeground(STOP_FOREGROUND_DETACH)
        startForeground(NOTIFICATION_ID, notification)
    }
    // endregion

    // region Utility Methods
    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun cleanup() {
        Log.d(TAG, "Cleaning up resources")
        try {
            windowManager?.removeView(overlayContainer)
        } catch (e: Exception) {
            Log.e(TAG, "Error removing overlay", e)
        }
        virtualDisplay?.release()
        mediaProjection?.stop()
        imageReader?.close()
        windowManager = null
        isProcessingScreenshot.set(false)
    }
    // endregion
}