package com.mahan.mcamera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: Button
    private lateinit var statusText: TextView
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "Camera permission is required.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.cameraPreview)
        captureButton = findViewById(R.id.captureButton)
        statusText = findViewById(R.id.statusText)
        cameraExecutor = Executors.newSingleThreadExecutor()

        captureButton.setOnClickListener { takePhoto() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val captureUseCase = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            imageCapture = captureUseCase

            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    captureUseCase
                )
                statusText.text = "CAMERA ACTIVE"
            } catch (error: Exception) {
                statusText.text = "CAMERA ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Could not start camera", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        captureButton.isEnabled = false
        statusText.text = "CAPTURING"

        val tempFile = File.createTempFile("mcamera_", ".jpg", cacheDir)
        val options = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                try {
                    val bitmapOptions = BitmapFactory.Options().apply { inMutable = true }
                    val bitmap = BitmapFactory.decodeFile(tempFile.absolutePath, bitmapOptions)
                        ?: throw IllegalStateException("Could not decode captured image")

                    // Native enhancement is intentionally subtle in this first build.
                    NativeImageProcessor.enhanceBitmap(bitmap)
                    saveToGallery(bitmap)
                    bitmap.recycle()
                    tempFile.delete()

                    runOnUiThread {
                        statusText.text = "PHOTO SAVED"
                        captureButton.isEnabled = true
                        Toast.makeText(this@MainActivity, "Saved to Pictures/M-Camera", Toast.LENGTH_SHORT).show()
                    }
                } catch (error: Exception) {
                    tempFile.delete()
                    runOnUiThread {
                        statusText.text = "SAVE ERROR"
                        captureButton.isEnabled = true
                        Toast.makeText(this@MainActivity, error.localizedMessage ?: "Photo processing failed", Toast.LENGTH_LONG).show()
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                tempFile.delete()
                runOnUiThread {
                    statusText.text = "CAPTURE ERROR"
                    captureButton.isEnabled = true
                    Toast.makeText(this@MainActivity, exception.message ?: "Capture failed", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun saveToGallery(bitmap: android.graphics.Bitmap) {
        val filename = "MCamera_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/M-Camera")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create gallery entry")

        try {
            contentResolver.openOutputStream(uri)?.use { stream ->
                if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, stream)) {
                    throw IllegalStateException("Could not encode JPEG")
                }
            } ?: throw IllegalStateException("Could not open gallery output")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val completed = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                contentResolver.update(uri, completed, null, null)
            }
        } catch (error: Exception) {
            contentResolver.delete(uri, null, null)
            throw error
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
