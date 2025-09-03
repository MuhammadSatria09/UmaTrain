// MainActivity.kt
package com.kudaprabowo.UmaTrain

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var mediaProjectionManager: MediaProjectionManager
    private lateinit var statusText: TextView

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.canDrawOverlays(this)) {
                requestMediaProjection()
            } else {
                statusText.text = "Overlay permission denied. Please enable it."
            }
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val serviceIntent = Intent(this, ScreenshotService::class.java).apply {
                putExtra("media_projection_result", result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)

            // ✅ Minimize the app after starting service
            minimizeApp()
        } else {
            statusText.text = "Screen capture permission denied."
            Toast.makeText(this, "Permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.status_text)
        mediaProjectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        checkServerResponse()
    }

    private fun checkServerResponse() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val response = URL("https://kudaprabowo.pythonanywhere.com/").readText()

                withContext(Dispatchers.Main) {
                    if (response.trim().isNotEmpty()) {
                        statusText.text = "$response"
                    } else {
                        continueAppLogic()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    statusText.text = "Connection failed: ${e.message}"
                }
            }
        }
    }

    private fun continueAppLogic() {
        statusText.text = "Granting permissions..."

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.canDrawOverlays(this)) {
                requestMediaProjection()
            } else {
                requestOverlayPermission()
            }
        } else {
            requestMediaProjection()
        }
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(intent)
    }

    private fun requestMediaProjection() {
        val permissionIntent = mediaProjectionManager.createScreenCaptureIntent()
        mediaProjectionLauncher.launch(permissionIntent)
    }

    // ✅ Minimize the app to background (like pressing Home)
    private fun minimizeApp() {
        finish() // Close MainActivity
        moveTaskToBack(true) // Move app to background
    }

}