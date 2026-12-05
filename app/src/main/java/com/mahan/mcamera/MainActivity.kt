package com.mahan.mcamera

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.MotionEvent
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import android.util.Size
import android.app.AlertDialog
import androidx.camera.video.*
import android.view.View

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: Button
    private lateinit var statusText: TextView
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomValue: TextView
    private lateinit var exposureSeek: SeekBar
    private lateinit var exposureValue: TextView
    private lateinit var resolutionSpinner: Spinner
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var videoMode = false
    private var camera: Camera? = null
    private var maxZoom = 1f
    private var exposureMin = 0
    private var exposureMax = 0
    private var selectedResolution = 0
    private var torchEnabled = false
    private var jpegQuality = 97
    private var showGrid = false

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
        zoomSeek = findViewById(R.id.zoomSeek)
        zoomValue = findViewById(R.id.zoomValue)
        exposureSeek = findViewById(R.id.exposureSeek)
        exposureValue = findViewById(R.id.exposureValue)
        resolutionSpinner = findViewById(R.id.resolutionSpinner)
        cameraExecutor = Executors.newSingleThreadExecutor()

        val choices = listOf("MAX • supported", "24 MP • if supported", "12 MP • if supported", "8 MP")
        resolutionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, choices)
        resolutionSpinner.setSelection(0)
        resolutionSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val next = when (position) { 1 -> 24; 2 -> 12; 3 -> 8; else -> 0 }
                if (next != selectedResolution) {
                    selectedResolution = next
                    if (camera != null) bindCameraUseCases()
                }
            }
        }

        captureButton.setOnClickListener {
            if (videoMode) toggleVideoRecording() else takePhoto()
        }
        findViewById<View>(R.id.settingsButton).setOnClickListener { showSettings() }
        findViewById<View>(R.id.flashButton).setOnClickListener {
            torchEnabled = !torchEnabled
            camera?.cameraControl?.enableTorch(torchEnabled)
            (it as TextView).text = if (torchEnabled) "⚡ ON" else "ϟ"
        }
        findViewById<View>(R.id.modePro).setOnClickListener {
            statusText.text = "PRO • EXPOSURE CONTROLS ACTIVE"
            exposureSeek.isEnabled = true
        }
        findViewById<View>(R.id.modeVideo).setOnClickListener {
            try {
                activeRecording?.stop()
                videoMode = true
                captureButton.text = "● REC"
                captureButton.isEnabled = true
                bindCameraUseCases()
                statusText.text = "VIDEO MODE • READY"
            } catch (error: Exception) {
                videoMode = false
                statusText.text = "VIDEO MODE ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Cannot start video mode", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View>(R.id.modePhoto).setOnClickListener {
            try {
                activeRecording?.stop()
                videoMode = false
                captureButton.text = ""
                captureButton.isEnabled = true
                bindCameraUseCases()
                statusText.text = "PHOTO MODE • AUTO EXPOSURE"
            } catch (error: Exception) {
                statusText.text = "PHOTO MODE ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Cannot switch to photo", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View>(R.id.modePortrait).setOnClickListener {
            statusText.text = "PORTRAIT • DEPTH EFFECT UNAVAILABLE"
            Toast.makeText(this, "Portrait depth processing is not implemented yet.", Toast.LENGTH_SHORT).show()
        }
        zoomSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val ratio = 1f + (maxZoom - 1f) * progress / 100f
                    camera?.cameraControl?.setZoomRatio(ratio)
                    zoomValue.text = String.format(Locale.US, "%.1fx", ratio)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        exposureSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && exposureMax > exposureMin) {
                    val index = exposureMin + progress
                    camera?.cameraControl?.setExposureCompensationIndex(index)
                    exposureValue.text = String.format(Locale.US, "%+.1f EV", index * (camera?.cameraInfo?.exposureState?.exposureCompensationStep?.toFloat() ?: 1f))
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point)
                    .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                camera?.cameraControl?.startFocusAndMetering(action)
            }
            true
        }

        findViewById<Button>(R.id.galleryButton).setOnClickListener { showGallery() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                providerFuture.get().unbindAll()
                bindCameraUseCases()
            } catch (error: Exception) {
                statusText.text = "CAMERA ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Could not start camera", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = ProcessCameraProvider.getInstance(this).get()
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }
        val selectorBuilder = ResolutionSelector.Builder()
        when (selectedResolution) {
            24 -> selectorBuilder.setResolutionStrategy(ResolutionStrategy(Size(6000, 4000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            12 -> selectorBuilder.setResolutionStrategy(ResolutionStrategy(Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            8 -> selectorBuilder.setResolutionStrategy(ResolutionStrategy(Size(3264, 2448), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            else -> selectorBuilder.setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
        }
        val selector = selectorBuilder.build()
        provider.unbindAll()
        if (videoMode) {
            imageCapture = null
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HIGHEST,
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .build()
            val video = VideoCapture.withOutput(recorder)
            videoCapture = video
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, video)
        } else {
            videoCapture = null
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(selector)
                .build()
            imageCapture = capture
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
        }
        camera?.cameraInfo?.zoomState?.observe(this) { state ->
            maxZoom = state.maxZoomRatio.coerceAtLeast(1f)
            val progress = if (maxZoom <= 1f) 0 else (((state.zoomRatio - 1f) / (maxZoom - 1f)) * 100f).toInt()
            if (!zoomSeek.isPressed) zoomSeek.progress = progress
            zoomValue.text = String.format(Locale.US, "%.1fx", state.zoomRatio)
        }
        val exposure = camera?.cameraInfo?.exposureState
        if (exposure?.isExposureCompensationSupported == true) {
            exposureMin = exposure.exposureCompensationRange.lower
            exposureMax = exposure.exposureCompensationRange.upper
            exposureSeek.max = exposureMax - exposureMin
            exposureSeek.progress = (exposure.exposureCompensationIndex - exposureMin).coerceIn(0, exposureSeek.max)
            exposureSeek.isEnabled = exposureMax > exposureMin
            exposureValue.text = "0.0 EV"
        } else {
            exposureMin = 0
            exposureMax = 0
            exposureSeek.max = 0
            exposureSeek.isEnabled = false
            exposureValue.text = "Not supported"
        }
        statusText.text = "CAMERA ACTIVE"
    }

    private fun showSettings() {
        val options = arrayOf("JPEG quality: $jpegQuality%", "Composition grid: " + if (showGrid) "ON" else "OFF", "Reset zoom")
        AlertDialog.Builder(this).setTitle("Camera settings").setItems(options) { _, which ->
            when (which) {
                0 -> AlertDialog.Builder(this).setTitle("JPEG quality")
                    .setSingleChoiceItems(arrayOf("95%", "97%", "100%"), when (jpegQuality) { 95 -> 0; 97 -> 1; else -> 2 }) { dialog, selected ->
                        jpegQuality = listOf(95, 97, 100)[selected]
                        dialog.dismiss()
                    }.setNegativeButton("Cancel", null).show()
                1 -> {
                    showGrid = !showGrid
                    findViewById<TextView>(R.id.gridOverlay).visibility = if (showGrid) View.VISIBLE else View.GONE
                }
                2 -> {
                    zoomSeek.progress = 0
                    camera?.cameraControl?.setZoomRatio(1f)
                }
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun toggleVideoRecording() {
        val capture = videoCapture ?: return
        if (activeRecording != null) {
            activeRecording?.stop()
            statusText.text = "SAVING VIDEO"
            captureButton.isEnabled = false
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "MCamera_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/M-Camera")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        activeRecording = capture.output.prepareRecording(this, output)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> statusText.text = "RECORDING"
                    is VideoRecordEvent.Finalize -> {
                        activeRecording = null
                        captureButton.isEnabled = true
                        statusText.text = if (event.hasError()) "VIDEO ERROR" else "VIDEO SAVED"
                        captureButton.text = "●"
                        if (event.hasError()) Toast.makeText(this, "Video error: " + event.error, Toast.LENGTH_LONG).show()
                        else Toast.makeText(this, "Saved to Movies/M-Camera", Toast.LENGTH_SHORT).show()
                    }
                }
            }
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
                    val bitmap = BitmapFactory.decodeFile(tempFile.absolutePath)
                        ?: throw IllegalStateException("Could not decode captured image")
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
                if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, jpegQuality, stream))
                    throw IllegalStateException("Could not encode JPEG")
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

    private fun showGallery() {
        val images = mutableListOf<Pair<String, Uri>>()
        val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media._ID)
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?" else null
        val args = if (selection != null) arrayOf("Pictures/M-Camera%") else null
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, args,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (cursor.moveToNext() && images.size < 40) {
                val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol).toString())
                images.add(cursor.getString(nameCol) to uri)
            }
        }
        if (images.isEmpty()) {
            Toast.makeText(this, "No M-Camera photos yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = images.map { it.first }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("M-Camera Gallery")
            .setItems(labels) { _, which ->
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(images[which].second, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroy() {
        activeRecording?.stop()
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
