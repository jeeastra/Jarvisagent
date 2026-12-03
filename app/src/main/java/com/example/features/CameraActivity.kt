package com.example.features

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Transparent photo capture activity using MediaStore URI + system camera intent
 * (requires zero CAMERA runtime permission).
 */
class CameraActivity : ComponentActivity() {

    private var outputUri: Uri? = null

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = outputUri
        if (success && uri != null) {
            runCatching {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()?.let { bmp ->
                onPhotoCaptured?.invoke(bmp)
            }
        }
        onPhotoCaptured = null
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "jarvis_vision_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        outputUri = uri
        if (uri != null) {
            takePictureLauncher.launch(uri)
        } else {
            onPhotoCaptured = null
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
    }

    companion object {
        var onPhotoCaptured: ((android.graphics.Bitmap) -> Unit)? = null

        fun launch(context: android.content.Context, callback: (android.graphics.Bitmap) -> Unit) {
            onPhotoCaptured = callback
            context.startActivity(
                Intent(context, CameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
