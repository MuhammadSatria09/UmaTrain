// TextRecognitionHelper.kt
package com.kudaprabowo.UmaTrain

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import androidx.annotation.WorkerThread
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class TextRecognitionHelper {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @WorkerThread
    fun recognizeTextFromRegion(bitmap: Bitmap, region: Rect, callback: (List<String>) -> Unit) {
        // Crop the bitmap to the region
        val croppedBitmap = Bitmap.createBitmap(
            bitmap,
            region.left,
            region.top,
            region.width(),
            region.height()
        )

        val image = InputImage.fromBitmap(croppedBitmap, 0)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val texts = extractTextLines(visionText)
                callback(texts)
            }
            .addOnFailureListener { e ->
                Log.e("TextRecognition", "OCR failed", e)
                callback(emptyList())
            }
    }

    private fun extractTextLines(visionText: Text): List<String> {
        return visionText.textBlocks
            .flatMap { block -> block.lines }
            .map { line -> line.text }
            .filter { text -> text.trim().isNotEmpty() }
    }

    fun shutdown() {
        recognizer.close()
    }
}