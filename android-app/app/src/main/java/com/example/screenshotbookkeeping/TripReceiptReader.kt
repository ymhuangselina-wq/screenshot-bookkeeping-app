package com.example.screenshotbookkeeping

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal suspend fun readTripReceipt(context: Context, uri: Uri): TripReceipt? = withContext(Dispatchers.IO) {
    val image = InputImage.fromFilePath(context, uri)
    val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    try {
        suspendCancellableCoroutine { continuation ->
            recognizer.process(image).addOnCompleteListener { task ->
                if (continuation.isActive) {
                    val receipt = if (task.isSuccessful) {
                        val text = task.result.textBlocks.flatMap { it.lines }
                            .sortedBy { it.boundingBox?.top ?: Int.MAX_VALUE }
                            .joinToString("\n") { it.text }
                        TripReceipt.parse(text)
                    } else null
                    continuation.resume(receipt)
                }
            }
        }
    } finally {
        recognizer.close()
    }
}
