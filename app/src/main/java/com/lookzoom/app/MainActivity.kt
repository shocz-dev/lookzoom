package com.lookzoom.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import android.view.animation.LinearInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.lookzoom.app.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shows the camera. The round button starts a guide. The app looks at the
 * camera view, scans it and picks the best picture it can take. It draws an
 * orange rectangle around that picture, with a line from the middle of the
 * screen to the middle of the rectangle. The user moves the phone to make
 * the line short. When the aim dot reaches the middle of the rectangle, the
 * camera zooms in. At the top zoom the app takes one picture and stops.
 * The zoom bar sets a fixed zoom and the icon switches cameras.
 */
class MainActivity : AppCompatActivity() {

    private enum class Phase { IDLE, ZOOMING, CAPTURING }

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var objectDetector: ObjectDetector? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val detectBusy = AtomicBoolean(false)

    @Volatile
    private var isGuiding = false
    private var phase = Phase.IDLE
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var zoomAnimator: ValueAnimator? = null
    private var lastZoom = 1f
    private var highlightedPreset: TextView? = null
    private var presets: List<Pair<TextView, Float>> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var queueCapture: Runnable? = null

    // Best object found in the camera view, in overlay pixels.
    private var currentTarget: RectF? = null
    private var targetSeenAt = 0L

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                updateButton()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        presets = listOf(
            binding.preset05 to 0.5f,
            binding.preset1 to 1.0f,
            binding.preset2 to 2.0f,
            binding.preset4 to 4.0f,
            binding.preset8 to 8.0f,
        )
        for ((view, ratio) in presets) {
            view.setOnClickListener { onPresetClick(ratio) }
        }
        binding.guideButton.setOnClickListener { onGuideButtonClick() }
        binding.switchCameraButton.setOnClickListener { onSwitchCameraClick() }
        binding.guideOverlay.setActive(false)

        objectDetector = ObjectDetection.getClient(
            ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
                .enableMultipleObjects()
                .enableClassification()
                .build(),
        )

        if (hasCameraPermission()) {
            startCamera()
        } else {
            updateButton()
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun onGuideButtonClick() {
        when {
            !hasCameraPermission() -> permissionLauncher.launch(Manifest.permission.CAMERA)
            isGuiding -> endGuide()
            else -> startGuide()
        }
    }

    private fun onSwitchCameraClick() {
        if (!hasCameraPermission()) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        startCamera()
    }

    private fun onPresetClick(ratio: Float) {
        val cam = camera ?: return
        if (isGuiding) endGuide()
        cancelZoomAnimation()
        val info = cam.cameraInfo.zoomState.value
        val minZoom = info?.minZoomRatio ?: 1f
        val maxZoom = info?.maxZoomRatio ?: 1f
        val zoom = ratio.coerceIn(minZoom, maxZoom)
        lastZoom = zoom
        cam.cameraControl.setZoomRatio(zoom)
        highlightZoom(zoom)
    }

    private fun startCamera() {
        camera = null
        imageCapture = null
        updateButton()
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val previewSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1920, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()
                val preview = Preview.Builder()
                    .setResolutionSelector(previewSelector)
                    .build()
                    .also {
                        it.setSurfaceProvider(binding.previewView.surfaceProvider)
                    }
                // The photo uses the best 16:9 size the camera has, at top JPEG quality.
                val photoSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build()
                val photo = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100)
                    .setResolutionSelector(photoSelector)
                    .setTargetRotation(binding.previewView.display?.rotation ?: Surface.ROTATION_0)
                    .build()
                // Small 16:9 frames for the object finder. Only the newest frame is kept.
                val analysisSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 360),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(analysisSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(analysisExecutor) { image -> analyzeFrame(image) } }
                provider.unbindAll()
                val wanted = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }
                val other = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                camera = try {
                    provider.bindToLifecycle(this, wanted, preview, photo, analysis)
                } catch (e: Exception) {
                    // Some cameras cannot run the frame analysis. Try again without it.
                    try {
                        provider.bindToLifecycle(this, wanted, preview, photo)
                    } catch (e2: Exception) {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                        provider.bindToLifecycle(this, other, preview, photo)
                    }
                }
                imageCapture = photo
            } catch (e: Exception) {
                camera = null
                imageCapture = null
                Toast.makeText(this, R.string.camera_error, Toast.LENGTH_LONG).show()
            }
            configureZoomControls()
            val cam = camera
            cancelZoomAnimation()
            cancelQueuedCapture()
            phase = Phase.IDLE
            lastZoom = 1f
            currentTarget = null
            targetSeenAt = 0L
            if (cam != null && isGuiding) {
                cam.cameraControl.setZoomRatio(1f)
                highlightZoom(1f)
            } else {
                highlightZoom(camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f)
            }
            updateButton()
        }, ContextCompat.getMainExecutor(this))
    }

    /** Shows only the zoom presets the current camera can use. */
    private fun configureZoomControls() {
        val info = camera?.cameraInfo?.zoomState?.value
        val minZoom = info?.minZoomRatio ?: 1f
        val maxZoom = info?.maxZoomRatio ?: 1f
        for ((view, ratio) in presets) {
            val usable = ratio >= minZoom - 0.01f && ratio <= maxZoom + 0.01f
            view.isEnabled = usable
            view.alpha = if (usable) 1f else 0.35f
            if (!usable) view.isSelected = false
        }
        highlightedPreset = null
    }

    /** Marks the zoom preset nearest to [zoom] as selected. */
    private fun highlightZoom(zoom: Float) {
        var best: TextView? = null
        var bestDiff = Float.MAX_VALUE
        for ((view, ratio) in presets) {
            if (!view.isEnabled) {
                if (view.isSelected) view.isSelected = false
                continue
            }
            val diff = abs(ratio - zoom)
            if (diff < bestDiff) {
                bestDiff = diff
                best = view
            }
        }
        if (best === highlightedPreset) return
        highlightedPreset?.isSelected = false
        best?.isSelected = true
        highlightedPreset = best
    }

    private fun startGuide() {
        val cam = camera ?: return
        isGuiding = true
        phase = Phase.IDLE
        lastZoom = 1f
        currentTarget = null
        targetSeenAt = 0L
        cancelZoomAnimation()
        cancelQueuedCapture()
        cam.cameraControl.setZoomRatio(1f)
        highlightZoom(1f)
        binding.guideOverlay.setActive(true)
        binding.guideOverlay.setTarget(null, false, getString(R.string.hint_find))
        updateButton()
    }

    /** Hides the guide, stops the zoom and resets the zoom to 1x. */
    private fun endGuide() {
        isGuiding = false
        phase = Phase.IDLE
        currentTarget = null
        targetSeenAt = 0L
        cancelZoomAnimation()
        cancelQueuedCapture()
        lastZoom = 1f
        camera?.cameraControl?.setZoomRatio(1f)
        binding.guideOverlay.setActive(false)
        highlightZoom(1f)
        updateButton()
    }

    private fun cancelZoomAnimation() {
        val animator = zoomAnimator
        zoomAnimator = null
        animator?.cancel()
    }

    private fun cancelQueuedCapture() {
        queueCapture?.let { handler.removeCallbacks(it) }
        queueCapture = null
    }

    /** Zooms from the current zoom to the top guide zoom, then takes a picture. */
    private fun startZoomIn() {
        val cam = camera ?: return
        val info = cam.cameraInfo.zoomState.value
        val minZoom = maxOf(1f, info?.minZoomRatio ?: 1f)
        val target = min(info?.maxZoomRatio ?: 1f, MAX_GUIDE_ZOOM)
        val start = info?.zoomRatio ?: 1f
        cancelZoomAnimation()
        cancelQueuedCapture()
        if (target <= start + 0.01f) {
            phase = Phase.CAPTURING
            scheduleCapture(400L)
            return
        }
        phase = Phase.ZOOMING
        val range = (target - minZoom).coerceAtLeast(0.01f)
        val fraction = ((target - start) / range).coerceIn(0.3f, 1f)
        zoomAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = (ZOOM_MS * fraction).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                val zoom = animator.animatedValue as Float
                lastZoom = zoom
                cam.cameraControl.setZoomRatio(zoom)
                highlightZoom(zoom)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation !== zoomAnimator) return
                    zoomAnimator = null
                    if (isGuiding && phase == Phase.ZOOMING) {
                        phase = Phase.CAPTURING
                        scheduleCapture(350L)
                    }
                }
            })
            start()
        }
    }

    /** The aim left the rectangle. Stop the zoom in and go back to 1x. */
    private fun resetZoomToStart() {
        val cam = camera ?: return
        cancelZoomAnimation()
        cancelQueuedCapture()
        phase = Phase.IDLE
        val current = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
        if (current <= 1.01f) {
            lastZoom = 1f
            highlightZoom(1f)
            return
        }
        zoomAnimator = ValueAnimator.ofFloat(current, 1f).apply {
            duration = ZOOM_RESET_MS
            addUpdateListener { animator ->
                val zoom = animator.animatedValue as Float
                lastZoom = zoom
                cam.cameraControl.setZoomRatio(zoom)
                highlightZoom(zoom)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation === zoomAnimator) zoomAnimator = null
                }
            })
            start()
        }
    }

    private fun scheduleCapture(delayMs: Long) {
        cancelQueuedCapture()
        val task = Runnable {
            queueCapture = null
            if (isGuiding && phase == Phase.CAPTURING) capturePhoto()
        }
        queueCapture = task
        handler.postDelayed(task, delayMs)
    }

    /** Takes one photo and saves it to the phone gallery. */
    private fun capturePhoto() {
        val capture = imageCapture ?: return
        val name = "LookZoom_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val options: ImageCapture.OutputFileOptions =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LookZoom")
                }
                ImageCapture.OutputFileOptions.Builder(
                    contentResolver,
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    values,
                ).build()
            } else {
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "LookZoom")
                dir.mkdirs()
                ImageCapture.OutputFileOptions.Builder(File(dir, name)).build()
            }
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (!isGuiding) return
                    Toast.makeText(this@MainActivity, R.string.picture_saved, Toast.LENGTH_LONG).show()
                    endGuide()
                }

                override fun onError(exception: ImageCaptureException) {
                    if (!isGuiding) return
                    Toast.makeText(this@MainActivity, R.string.picture_error, Toast.LENGTH_LONG).show()
                    endGuide()
                }
            },
        )
    }

    /** Runs on the analysis thread. Sends one frame at a time to the object finder. */
    private fun analyzeFrame(image: ImageProxy) {
        if (!isGuiding || !detectBusy.compareAndSet(false, true)) {
            image.close()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastDetectAt < DETECT_INTERVAL_MS) {
            detectBusy.set(false)
            image.close()
            return
        }
        lastDetectAt = now
        val media = image.image
        val detector = objectDetector
        if (media == null || detector == null) {
            detectBusy.set(false)
            image.close()
            return
        }
        val rotation = image.imageInfo.rotationDegrees
        val uprightW = if (rotation == 90 || rotation == 270) image.height else image.width
        val uprightH = if (rotation == 90 || rotation == 270) image.width else image.height
        detector.process(InputImage.fromMediaImage(media, rotation))
            .addOnSuccessListener { objects -> onObjectsFound(objects, uprightW, uprightH) }
            .addOnFailureListener { onObjectsFound(emptyList(), uprightW, uprightH) }
            .addOnCompleteListener {
                detectBusy.set(false)
                image.close()
            }
    }

    /**
     * Picks the best picture in the camera view. A good picture has a clear
     * subject, a good size, sits inside the screen with some room around it,
     * and often shows a place, plant or other scene. The result is shown on
     * the overlay and starts the zoom when the aim reaches the rectangle middle.
     */
    private fun onObjectsFound(objects: List<DetectedObject>, imageW: Int, imageH: Int) {
        if (!isGuiding) return
        val view = binding.guideOverlay
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 1f || vh <= 1f || imageW <= 0 || imageH <= 0) return
        // The preview fills the screen and shows the middle of the 16:9 frame.
        val scale = maxOf(vw / imageW, vh / imageH)
        val offX = (vw - imageW * scale) / 2f
        val offY = (vh - imageH * scale) / 2f
        val minSide = DETECT_MIN_SIDE_DP * resources.displayMetrics.density
        val prev = currentTarget
        var bestScore = -1f
        var bestRect: RectF? = null
        for (obj in objects) {
            val box = obj.boundingBox
            val confidence = obj.labels.maxOfOrNull { it.confidence } ?: 0.5f
            if (confidence < MIN_CONFIDENCE) continue
            val rect = RectF(
                (box.left * scale + offX).coerceIn(0f, vw),
                (box.top * scale + offY).coerceIn(0f, vh),
                (box.right * scale + offX).coerceIn(0f, vw),
                (box.bottom * scale + offY).coerceIn(0f, vh),
            )
            if (rect.width() < minSide || rect.height() < minSide) continue
            val areaScore = ((rect.width() * rect.height()) / (vw * vh) * 3f).coerceIn(0f, 1f)
            val dx = (rect.centerX() - vw / 2f) / (vw / 2f)
            val dy = (rect.centerY() - vh / 2f) / (vh / 2f)
            val centerScore = (1f - hypot(dx, dy) / 1.4142f).coerceIn(0f, 1f)
            // Prefer a picture with some room around it, not cut by the screen edge.
            val room = minOf(rect.left, rect.top, vw - rect.right, vh - rect.bottom).coerceAtLeast(0f)
            val insideScore = (room / (minOf(vw, vh) * 0.08f)).coerceIn(0f, 1f)
            var score = confidence *
                (0.30f + 0.35f * areaScore + 0.20f * centerScore + 0.15f * insideScore) *
                sceneBoost(obj.labels)
            // Stay on the object we already follow so the guide does not jump around.
            if (prev != null && overlap(rect, prev) > TRACK_OVERLAP) score *= 1.3f
            if (score > bestScore) {
                bestScore = score
                bestRect = rect
            }
        }
        val now = SystemClock.uptimeMillis()
        if (bestRect != null) {
            currentTarget = bestRect
            targetSeenAt = now
        } else if (currentTarget != null && now - targetSeenAt > TARGET_LOST_MS) {
            currentTarget = null
        }
        updateGuide()
    }

    /** Gives a small boost to labels that often make a good landscape or scene picture. */
    private fun sceneBoost(labels: List<DetectedObject.Label>): Float {
        var boost = 1f
        for (label in labels) {
            val text = label.text.lowercase(Locale.US)
            if (label.confidence < 0.3f) continue
            if (SCENE_WORDS.any { text.contains(it) }) boost = maxOf(boost, 1.25f)
        }
        return boost
    }

    /** Share of the smaller rectangle inside the larger one. */
    private fun overlap(a: RectF, b: RectF): Float {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f) return 0f
        val inter = w * h
        val smaller = min(a.width() * a.height(), b.width() * b.height())
        return if (smaller <= 0f) 0f else inter / smaller
    }

    /** Draws the target and the guide line. Starts the zoom when the line is short. */
    private fun updateGuide() {
        if (!isGuiding) return
        val view = binding.guideOverlay
        val target = currentTarget
        if (target == null) {
            view.setTarget(null, false, getString(R.string.hint_find))
            if (phase != Phase.IDLE) resetZoomToStart()
            return
        }
        val cx = view.width / 2f
        val cy = view.height / 2f
        // The aim must come close to the middle of the rectangle, so the line is short.
        val tolerance = maxOf(10f * resources.displayMetrics.density, min(target.width(), target.height()) * 0.12f)
        val aligned = hypot(target.centerX() - cx, target.centerY() - cy) <= tolerance
        view.setTarget(target, aligned)

        when (phase) {
            Phase.IDLE -> if (aligned) startZoomIn()
            Phase.ZOOMING -> if (!aligned) resetZoomToStart()
            Phase.CAPTURING -> if (!aligned) resetZoomToStart()
        }
    }

    private fun updateButton() {
        val hasPermission = hasCameraPermission()
        val label = when {
            !hasPermission -> getString(R.string.allow_camera)
            isGuiding -> getString(R.string.stop_guide)
            else -> getString(R.string.start_guide)
        }
        binding.guideCaption.text = label
        binding.guideButton.contentDescription = label
        binding.guideButton.isSelected = isGuiding
        binding.guideButton.isEnabled = if (hasPermission) camera != null || isGuiding else true
    }

    override fun onDestroy() {
        cancelZoomAnimation()
        cancelQueuedCapture()
        objectDetector?.close()
        objectDetector = null
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val MAX_GUIDE_ZOOM = 4f
        private const val ZOOM_MS = 2500L
        private const val ZOOM_RESET_MS = 300L
        private const val DETECT_INTERVAL_MS = 250L
        private const val MIN_CONFIDENCE = 0.3f
        private const val DETECT_MIN_SIDE_DP = 40f
        private const val TRACK_OVERLAP = 0.5f
        private const val TARGET_LOST_MS = 700L
        private val SCENE_WORDS = listOf(
            "place", "landscape", "nature", "plant", "tree", "flower", "sky", "mountain",
            "water", "beach", "sea", "lake", "forest", "building", "outdoor", "park",
        )

        @Volatile
        private var lastDetectAt = 0L
    }
}
