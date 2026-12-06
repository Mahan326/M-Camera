package com.mahan.mcamera

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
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
    private lateinit var processingOverlay: View
    private lateinit var processingImage: ImageView
    private lateinit var processingStatus: TextView
    private lateinit var processingTimer: TextView
    private var processingStartedAt = 0L
    private val processingTicker = object : Runnable {
        override fun run() {
            if (processingStartedAt > 0L) {
                val elapsed = (SystemClock.elapsedRealtime() - processingStartedAt).coerceAtLeast(0L) / 1000.0
                processingTimer.text = String.format(Locale.US, "%.1f s", elapsed)
                uiHandler.postDelayed(this, 100L)
            }
        }
    }
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var videoMode = false
    private var proMode = false
    private var camera: Camera? = null
    private var maxZoom = 1f
    private var exposureMin = 0
    private var exposureMax = 0
    private var selectedResolution = 0
    private var torchEnabled = false
    private var jpegQuality = 97
    private var showGrid = false
    private var recordingStartedAt = 0L
    private val uiHandler = Handler(Looper.getMainLooper())
    private var activeModeView: TextView? = null
    private var supportedJpegSizes: List<Size> = emptyList()
    private val recordingTicker = object : Runnable {
        override fun run() {
            if (activeRecording != null && recordingStartedAt > 0L) {
                val seconds = ((System.currentTimeMillis() - recordingStartedAt) / 1000L).coerceAtLeast(0L)
                statusText.text = "● REC  " + String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
                uiHandler.postDelayed(this, 500L)
            }
        }
    }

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
        exposureSeek.visibility = View.GONE
        exposureValue.visibility = View.GONE
        resolutionSpinner = findViewById(R.id.resolutionSpinner)
        processingOverlay = findViewById(R.id.processingOverlay)
        processingImage = findViewById(R.id.processingImage)
        processingStatus = findViewById(R.id.processingStatus)
        processingTimer = findViewById(R.id.processingTimer)
        cameraExecutor = Executors.newSingleThreadExecutor()

        resolutionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Detecting camera sizes…"))
        resolutionSpinner.setSelection(0)
        resolutionSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (supportedJpegSizes.isNotEmpty() && position in supportedJpegSizes.indices) {
                    selectedResolution = position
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
        findViewById<TextView>(R.id.modePro).setOnClickListener {
            selectMode(it)
            proMode = true
            videoMode = false
            if (camera != null) bindCameraUseCases()
            captureButton.text = "●"
            captureButton.contentDescription = "Take photo"
            captureButton.setTextColor(android.graphics.Color.WHITE)
            exposureSeek.visibility = View.VISIBLE
            exposureValue.visibility = View.VISIBLE
            statusText.text = "PRO • MANUAL EXPOSURE"
            exposureSeek.isEnabled = exposureMax > exposureMin
        }
        findViewById<View>(R.id.modeVideo).setOnClickListener {
            try {
                activeRecording?.stop()
                selectMode(it)
                proMode = false
                exposureSeek.visibility = View.GONE
                exposureValue.visibility = View.GONE
                resetAutoExposure()
                videoMode = true
                captureButton.text = "●"
                captureButton.setBackgroundResource(R.drawable.bg_shutter)
                captureButton.contentDescription = "Start video recording"
                captureButton.setTextColor(android.graphics.Color.WHITE)
                captureButton.isEnabled = true
                bindCameraUseCases()
                statusText.text = "VIDEO • READY TO RECORD"
            } catch (error: Exception) {
                videoMode = false
                statusText.text = "VIDEO MODE ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Cannot start video mode", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View>(R.id.modePhoto).setOnClickListener {
            try {
                activeRecording?.stop()
                selectMode(it)
                proMode = false
                exposureSeek.visibility = View.GONE
                exposureValue.visibility = View.GONE
                resetAutoExposure()
                videoMode = false
                captureButton.text = "●"
                captureButton.contentDescription = if (videoMode) "Start video recording" else "Take photo"
                captureButton.setTextColor(android.graphics.Color.WHITE)
                captureButton.isEnabled = true
                bindCameraUseCases()
                statusText.text = "PHOTO • AUTO EXPOSURE"
            } catch (error: Exception) {
                statusText.text = "PHOTO MODE ERROR"
                Toast.makeText(this, error.localizedMessage ?: "Cannot switch to photo", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<TextView>(R.id.modePortrait).setOnClickListener {
            selectMode(it)
            proMode = false
            exposureSeek.visibility = View.GONE
            exposureValue.visibility = View.GONE
            resetAutoExposure()
            videoMode = false
            if (camera != null) bindCameraUseCases()
            captureButton.text = "●"
            statusText.text = "PORTRAIT • DEPTH EFFECT NOT AVAILABLE YET"
            Toast.makeText(this, "Portrait depth effect is not implemented yet.", Toast.LENGTH_SHORT).show()
        }
        selectMode(findViewById(R.id.modePhoto))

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

    private fun resetAutoExposure() {
        val state = camera?.cameraInfo?.exposureState
        if (state?.isExposureCompensationSupported == true && state.exposureCompensationIndex != 0) {
            camera?.cameraControl?.setExposureCompensationIndex(0)
        }
        exposureValue.text = "AUTO"
    }

    private fun selectMode(view: View) {
        val ids = listOf(R.id.modePro, R.id.modeVideo, R.id.modePhoto, R.id.modePortrait)
        ids.forEach { id ->
            val item = findViewById<TextView>(id)
            item.setBackgroundResource(if (item.id == view.id) R.drawable.bg_mode_selected else android.R.color.transparent)
            item.setTextColor(if (item.id == view.id) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            item.setTypeface(null, if (item.id == view.id) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        activeModeView = view as? TextView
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
        if (supportedJpegSizes.isEmpty()) {
            val backInfo = provider.availableCameraInfos.firstOrNull { info ->
                try { Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                catch (_: Exception) { false }
            }
            val map = backInfo?.let { Camera2CameraInfo.from(it).getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) }
            val allSizes = (map?.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList())
                .filter { it.width > 0 && it.height > 0 }
                .distinctBy { it.width.toLong() * it.height }
                .sortedByDescending { it.width.toLong() * it.height }
            if (allSizes.isEmpty()) {
                supportedJpegSizes = listOf(Size(3264, 2448))
            } else {
                fun closestMp(target: Double): Size = allSizes.minBy { size ->
                    kotlin.math.abs(size.width.toLong() * size.height / 1_000_000.0 - target)
                }
                supportedJpegSizes = listOf(allSizes.first(), closestMp(24.0), closestMp(12.0), closestMp(8.0))
                    .distinctBy { it.width.toLong() * it.height }
            }
            val labels = supportedJpegSizes.mapIndexed { index, size ->
                val mp = size.width.toLong() * size.height / 1_000_000.0
                val prefix = when (index) { 0 -> "MAX"; else -> "Closest to ${listOf(0, 24, 12, 8)[index]} MP" }
                String.format(Locale.US, "%s • %.1f MP (%d×%d)", prefix, mp, size.width, size.height)
            }
            resolutionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            selectedResolution = 0
            resolutionSpinner.setSelection(0)
        }
        val targetSize = supportedJpegSizes[selectedResolution.coerceIn(0, supportedJpegSizes.lastIndex)]
        val selector = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(targetSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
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
            exposureSeek.isEnabled = proMode && exposureMax > exposureMin
            exposureValue.text = if (proMode) "0.0 EV" else "AUTO"
        } else {
            exposureMin = 0
            exposureMax = 0
            exposureSeek.max = 0
            exposureSeek.isEnabled = false
            exposureValue.text = if (proMode) "Not supported" else "AUTO"
        }
        exposureSeek.visibility = if (proMode) View.VISIBLE else View.GONE
        exposureValue.visibility = if (proMode) View.VISIBLE else View.GONE
        statusText.text = if (videoMode) "VIDEO • READY" else if (proMode) "PRO • MANUAL EXPOSURE" else "PHOTO • AUTO EXPOSURE"
        findViewById<TextView>(R.id.resolutionLabel).text = String.format(Locale.US, "%.1fMP", targetSize.width.toLong() * targetSize.height / 1_000_000.0)
    }

    private fun showSettings() {
        val aiInstalled = NafNetModelInstaller.installedModel(this) != null
        val options = arrayOf(
            "JPEG quality: $jpegQuality%",
            "Composition grid: " + if (showGrid) "ON" else "OFF",
            "Reset zoom",
            if (aiInstalled) "NAFNet AI denoiser: INSTALLED" else "Download NAFNet AI denoiser (about 108 MB)"
        )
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
                3 -> {
                    if (aiInstalled) {
                        AlertDialog.Builder(this)
                            .setTitle("NAFNet AI denoiser")
                            .setMessage("The offline model is installed. AI denoising is enabled for photos up to 12 MP to limit memory use. Larger photos continue using the standard processing path.")
                            .setPositiveButton("OK", null)
                            .show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Download AI model?")
                            .setMessage("Downloads the NAFNet SIDD model (about 108 MB). The file is SHA-256 verified before installation. After installation, photo denoising runs offline.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Download") { _, _ -> downloadNafNetModel() }
                            .show()
                    }
                }
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun downloadNafNetModel() {
        captureButton.isEnabled = false
        statusText.text = "DOWNLOADING AI MODEL"
        Toast.makeText(this, "Downloading NAFNet model…", Toast.LENGTH_SHORT).show()
        cameraExecutor.execute {
            try {
                val model = NafNetModelInstaller.install(this) { downloaded, total ->
                    val percent = if (total > 0L) (downloaded * 100L / total).toInt() else 0
                    runOnUiThread {
                        statusText.text = "AI MODEL $percent%"
                    }
                }
                runOnUiThread {
                    captureButton.isEnabled = true
                    statusText.text = "NAFNET AI READY"
                    Toast.makeText(this, "AI model installed and verified.", Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    captureButton.isEnabled = true
                    statusText.text = "AI MODEL DOWNLOAD FAILED"
                    Toast.makeText(this, error.localizedMessage ?: "AI model download failed", Toast.LENGTH_LONG).show()
                }
            }
        }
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
                    is VideoRecordEvent.Start -> {
                        recordingStartedAt = System.currentTimeMillis()
                        statusText.text = "● REC  00:00"
                        uiHandler.removeCallbacks(recordingTicker)
                        uiHandler.post(recordingTicker)
                        captureButton.text = ""
                        captureButton.setBackgroundResource(R.drawable.bg_shutter_recording)
                        captureButton.contentDescription = "Stop video recording"
                        captureButton.setTextColor(android.graphics.Color.RED)
                    }
                    is VideoRecordEvent.Finalize -> {
                        uiHandler.removeCallbacks(recordingTicker)
                        recordingStartedAt = 0L
                        activeRecording = null
                        captureButton.isEnabled = true
                        statusText.text = if (event.hasError()) "VIDEO ERROR" else "VIDEO SAVED"
                        captureButton.text = "●"
                        captureButton.setBackgroundResource(R.drawable.bg_shutter)
                        captureButton.contentDescription = "Start video recording"
                        captureButton.setTextColor(android.graphics.Color.WHITE)
                        if (event.hasError()) Toast.makeText(this, "Video error: " + event.error, Toast.LENGTH_LONG).show()
                        else Toast.makeText(this, "Saved to Movies/M-Camera", Toast.LENGTH_SHORT).show()
                    }
                }
            }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        captureButton.isEnabled = false
        statusText.text = "CAPTURING PHOTO"
        val tempFile = File.createTempFile("mcamera_", ".jpg", cacheDir)
        val options = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                var bitmap: android.graphics.Bitmap? = null
                var previewBitmap: android.graphics.Bitmap? = null
                try {
                    bitmap = BitmapFactory.decodeFile(tempFile.absolutePath)
                        ?: throw IllegalStateException("Could not decode captured image")
                    val capturedWidth = bitmap.width
                    val capturedHeight = bitmap.height
                    val capturedMp = capturedWidth.toLong() * capturedHeight / 1_000_000.0
                    val scale = minOf(1.0, 1280.0 / maxOf(capturedWidth, capturedHeight))
                    previewBitmap = android.graphics.Bitmap.createScaledBitmap(
                        bitmap,
                        (capturedWidth * scale).toInt().coerceAtLeast(1),
                        (capturedHeight * scale).toInt().coerceAtLeast(1),
                        true
                    )
                    processingStartedAt = SystemClock.elapsedRealtime()
                    runOnUiThread {
                        processingImage.setImageBitmap(previewBitmap)
                        processingStatus.text = "ORIGINAL CAPTURED • ENHANCING"
                        processingTimer.text = "0.0 s"
                        processingOverlay.visibility = View.VISIBLE
                        uiHandler.removeCallbacks(processingTicker)
                        uiHandler.post(processingTicker)
                        statusText.text = "PROCESSING PHOTO"
                    }

                    // Keep the untouched camera JPEG as a separate gallery file.
                    saveToGallery(bitmap, "Original")
                    val sourceBitmap = bitmap ?: throw IllegalStateException("Captured bitmap is unavailable.")
                    val aiModel = NafNetModelInstaller.installedModel(this@MainActivity)
                    val useNafNet = aiModel != null &&
                        capturedWidth.toLong() * capturedHeight.toLong() <= 12_000_000L
                    val processedBitmap = if (useNafNet) {
                        runOnUiThread { processingStatus.text = "NAFNET AI DENOISING" }
                        NafNetDenoiser.denoise(sourceBitmap, aiModel!!)
                    } else {
                        if (aiModel != null) {
                            runOnUiThread { processingStatus.text = "STANDARD PROCESSING • IMAGE TOO LARGE FOR AI MEMORY LIMIT" }
                        }
                        val success = ImageEnhancementEngine.process(sourceBitmap, this@MainActivity)
                        if (!success) throw IllegalStateException("Enhancement engine failed; original photo was preserved")
                        sourceBitmap
                    }
                    if (processedBitmap !== sourceBitmap) {
                        sourceBitmap.recycle()
                        bitmap = processedBitmap
                    }
                    saveToGallery(processedBitmap, "Enhanced")

                    val elapsed = (SystemClock.elapsedRealtime() - processingStartedAt).coerceAtLeast(0L) / 1000.0
                    val finalPreview = android.graphics.Bitmap.createScaledBitmap(
                        bitmap ?: throw IllegalStateException("Processed bitmap is unavailable."),
                        previewBitmap.width,
                        previewBitmap.height,
                        true
                    )
                    runOnUiThread {
                        uiHandler.removeCallbacks(processingTicker)
                        processingStartedAt = 0L
                        processingImage.setImageBitmap(finalPreview)
                        processingStatus.text = "ENHANCEMENT COMPLETE"
                        processingTimer.text = String.format(Locale.US, "Processing time: %.2f seconds", elapsed)
                        statusText.text = String.format(Locale.US, "SAVED • %.1f MP", capturedMp)
                        findViewById<TextView>(R.id.resolutionLabel).text = String.format(Locale.US, "%.1fMP", capturedMp)
                        captureButton.isEnabled = true
                        Toast.makeText(this@MainActivity, "Original and enhanced photos saved to Pictures/M-Camera", Toast.LENGTH_LONG).show()
                        uiHandler.postDelayed({
                            processingOverlay.visibility = View.GONE
                            processingImage.setImageDrawable(null)
                            if (previewBitmap !== bitmap && !previewBitmap.isRecycled) previewBitmap.recycle()
                            if (!finalPreview.isRecycled) finalPreview.recycle()
                        }, 1800L)
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        uiHandler.removeCallbacks(processingTicker)
                        processingStartedAt = 0L
                        processingStatus.text = "PROCESSING FAILED"
                        processingTimer.text = error.localizedMessage ?: "Unknown error"
                        statusText.text = "PHOTO ERROR"
                        captureButton.isEnabled = true
                        uiHandler.postDelayed({ processingOverlay.visibility = View.GONE }, 2500L)
                        Toast.makeText(this@MainActivity, error.localizedMessage ?: "Photo processing failed", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    tempFile.delete()
                    bitmap?.recycle()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                tempFile.delete()
                runOnUiThread {
                    uiHandler.removeCallbacks(processingTicker)
                    processingStartedAt = 0L
                    processingOverlay.visibility = View.GONE
                    statusText.text = "CAPTURE ERROR"
                    captureButton.isEnabled = true
                    Toast.makeText(this@MainActivity, exception.message ?: "Capture failed", Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun saveToGallery(bitmap: android.graphics.Bitmap, suffix: String) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val filename = "MCamera_" + stamp + "_" + suffix + ".jpg"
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
        AlertDialog.Builder(this)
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
        uiHandler.removeCallbacks(recordingTicker)
        uiHandler.removeCallbacks(processingTicker)
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
