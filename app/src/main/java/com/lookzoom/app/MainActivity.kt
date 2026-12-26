package com.lookzoom.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.PointF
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
import com.google.android.gms.tasks.Tasks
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
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shows the camera. The round button starts a guide. The app looks at the
 * camera view, scans it and picks the best picture it can take. It draws an
 * orange rectangle around that picture, with a line from the middle of the
 * screen to the middle of the subject now. The rectangle stays still, so it is
 * easy to aim. The live dot and line move with the camera. The user moves the
 * phone to make the line short. When the aim dot reaches the middle of the
 * live subject, the camera zooms in. At the top zoom the app takes one picture
 * and stops. The zoom bar sets a fixed zoom and the icon switches cameras.
 */
class MainActivity : AppCompatActivity() {

    private enum class Phase { IDLE, ZOOMING, CAPTURING }

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var objectDetector: ObjectDetector? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()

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

    // Best object found in the camera view, in overlay pixels. It is locked
    // for the whole guide, so the rectangle stays still on the screen.
    private var currentTarget: RectF? = null
    // While true, the app scans the view and keeps the best picture. No
    // rectangle is shown until the scan time is over and the best is locked.
    private var scanning = false
    private var scanStartAt = 0L
    private var scanBestScore = -1f
    private var scanBestRect: RectF? = null
    // Where the found subject is in the newest frame, in overlay pixels.
    private var liveSubject: RectF? = null

    // Small luma pictures of the newest frames. The app compares two frames
    // to see how far the camera view moved. It is used only on the analysis thread.
    private var prevLuma: IntArray? = null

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
            liveSubject = null
            prevLuma = null
            scanning = isGuiding
            scanStartAt = SystemClock.uptimeMillis()
            scanBestScore = -1f
            scanBestRect = null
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
        scanning = true
        scanStartAt = SystemClock.uptimeMillis()
        scanBestScore = -1f
        scanBestRect = null
        liveSubject = null
        prevLuma = null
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
        scanning = false
        scanBestRect = null
        liveSubject = null
        prevLuma = null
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

    /**
     * Runs on the analysis thread. It looks at one frame, measures how far the
     * camera view moved since the last frame, and finds the objects in the
     * frame. The frame is always closed at the end, so the camera never stops.
     */
    private fun analyzeFrame(image: ImageProxy) {
        try {
            if (!isGuiding) {
                prevLuma = null
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastDetectAt < DETECT_INTERVAL_MS) return
            lastDetectAt = now

            val luma = sampleLuma(image)
            var shiftUx = 0f
            var shiftUy = 0f
            if (luma != null) {
                val prev = prevLuma
                if (prev != null) {
                    val shift = findShift(prev, luma)
                    if (shift[0] != 0 || shift[1] != 0) {
                        // Grid cells to frame pixels, then to upright pixels.
                        val bx = shift[0] * (image.width.toFloat() / LUMA_W)
                        val by = shift[1] * (image.height.toFloat() / LUMA_H)
                        when (image.imageInfo.rotationDegrees) {
                            90 -> {
                                shiftUx = -by
                                shiftUy = bx
                            }
                            180 -> {
                                shiftUx = -bx
                                shiftUy = -by
                            }
                            270 -> {
                                shiftUx = by
                                shiftUy = -bx
                            }
                            else -> {
                                shiftUx = bx
                                shiftUy = by
                            }
                        }
                    }
                }
                prevLuma = luma
            } else {
                prevLuma = null
            }

            val rotation = image.imageInfo.rotationDegrees
            val uprightW = if (rotation == 90 || rotation == 270) image.height else image.width
            val uprightH = if (rotation == 90 || rotation == 270) image.width else image.height
            val media = image.image
            val detector = objectDetector
            val objects: List<DetectedObject> = if (media != null && detector != null) {
                try {
                    Tasks.await(
                        detector.process(InputImage.fromMediaImage(media, rotation)),
                        DETECT_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS,
                    )
                } catch (e: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            runOnUiThread { onObjectsFound(objects, uprightW, uprightH, shiftUx, shiftUy) }
        } finally {
            image.close()
        }
    }

    /** Makes a small luma picture of the frame (about 64 x 36 values). */
    private fun sampleLuma(image: ImageProxy): IntArray? {
        val plane = image.planes.getOrNull(0) ?: return null
        val buf = plane.buffer
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return null
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buf.limit()
        val out = IntArray(LUMA_W * LUMA_H)
        for (gy in 0 until LUMA_H) {
            val sy = ((gy * 2 + 1) * h) / (LUMA_H * 2)
            val row = sy * rowStride
            for (gx in 0 until LUMA_W) {
                val sx = ((gx * 2 + 1) * w) / (LUMA_W * 2)
                val idx = row + sx * pixelStride
                out[gy * LUMA_W + gx] = if (idx < limit) buf.get(idx).toInt() and 0xFF else 0
            }
        }
        return out
    }

    /**
     * Finds how far the contents of [cur] moved compared with [prev], in
     * luma grid cells. Returns 0,0 when the view did not move in a clear way.
     */
    private fun findShift(prev: IntArray, cur: IntArray): IntArray {
        val zeroCost = shiftCost(prev, cur, 0, 0)
        var bestDx = 0
        var bestDy = 0
        var bestCost = zeroCost
        for (dy in -LUMA_SEARCH..LUMA_SEARCH) {
            for (dx in -LUMA_SEARCH..LUMA_SEARCH) {
                if (dx == 0 && dy == 0) continue
                val cost = shiftCost(prev, cur, dx, dy)
                if (cost < bestCost) {
                    bestCost = cost
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        // Only a clear move counts. A flat or noisy frame keeps the old place.
        if (bestCost * 10 > zeroCost * 9) return intArrayOf(0, 0)
        return intArrayOf(bestDx, bestDy)
    }

    /** Average luma difference when [cur] is moved by dx,dy against [prev]. */
    private fun shiftCost(prev: IntArray, cur: IntArray, dx: Int, dy: Int): Long {
        val x0 = maxOf(0, dx)
        val x1 = minOf(LUMA_W, LUMA_W + dx)
        val y0 = maxOf(0, dy)
        val y1 = minOf(LUMA_H, LUMA_H + dy)
        if (x0 >= x1 || y0 >= y1) return Long.MAX_VALUE
        var sum = 0L
        var count = 0L
        for (y in y0 until y1) {
            val curRow = y * LUMA_W
            val prevRow = (y - dy) * LUMA_W - dx
            for (x in x0 until x1) {
                sum += abs(cur[curRow + x] - prev[prevRow + x])
                count++
            }
        }
        return sum * 1000 / count
    }

    /**
     * Picks the best picture in the camera view. A good picture has a clear
     * subject, a good size, sits inside the screen with some room around it,
     * and often shows a place, plant or other scene.
     *
     * At first the app scans for a few seconds and keeps the best picture it
     * sees. Then it locks that picture and shows one rectangle. The rectangle
     * never moves. After the lock, the live subject moves with the camera: the
     * app moves it by the shift between frames and then, when it finds the
     * subject near that place, it puts the subject on the found object. The
     * line goes from the center dot to the live subject. When the live subject
     * reaches the center dot, the app zooms in and shoots.
     */
    private fun onObjectsFound(
        objects: List<DetectedObject>,
        imageW: Int,
        imageH: Int,
        shiftX: Float,
        shiftY: Float,
    ) {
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

        val candidates = ArrayList<RectF>()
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
            candidates.add(rect)
            val areaScore = ((rect.width() * rect.height()) / (vw * vh) * 3f).coerceIn(0f, 1f)
            val dx = (rect.centerX() - vw / 2f) / (vw / 2f)
            val dy = (rect.centerY() - vh / 2f) / (vh / 2f)
            val centerScore = (1f - hypot(dx, dy) / 1.4142f).coerceIn(0f, 1f)
            // Prefer a picture with some room around it, not cut by the screen edge.
            val room = minOf(rect.left, rect.top, vw - rect.right, vh - rect.bottom).coerceAtLeast(0f)
            val insideScore = (room / (minOf(vw, vh) * 0.08f)).coerceIn(0f, 1f)
            val score = confidence *
                (0.30f + 0.35f * areaScore + 0.20f * centerScore + 0.15f * insideScore) *
                sceneBoost(obj.labels)
            if (score > bestScore) {
                bestScore = score
                bestRect = rect
            }
        }

        if (scanning) {
            // Keep the best picture seen during the scan time. Show no rectangle yet.
            if (bestRect != null && bestScore > scanBestScore) {
                scanBestScore = bestScore
                scanBestRect = RectF(bestRect)
            }
            if (SystemClock.uptimeMillis() - scanStartAt >= GUIDE_SCAN_MS && scanBestRect != null) {
                scanning = false
                currentTarget = scanBestRect
                liveSubject = scanBestRect?.let { RectF(it) }
            }
            updateGuide()
            return
        }

        val target = currentTarget
        if (target == null) {
            updateGuide()
            return
        }
        // The rectangle stays still. The live subject moves with the camera.
        // First move it by the shift between the two frames.
        val prev = liveSubject ?: target
        val viewShiftX = shiftX * scale
        val viewShiftY = shiftY * scale
        val predCx = (prev.centerX() + viewShiftX).coerceIn(0f, vw)
        val predCy = (prev.centerY() + viewShiftY).coerceIn(0f, vh)
        // Then use a found object if it sits near the moved place.
        var pick: RectF? = null
        var pickDist = Float.MAX_VALUE
        for (rect in candidates) {
            val d = hypot(rect.centerX() - predCx, rect.centerY() - predCy)
            if (d < pickDist) {
                pickDist = d
                pick = rect
            }
        }
        val snapDist = maxOf(minOf(vw, vh) * 0.18f, prev.width() * 0.5f)
        liveSubject = if (pick != null && pickDist <= snapDist) {
            pick
        } else {
            // No object near the moved place. Keep the subject at the moved place.
            RectF(prev).apply { offsetTo(predCx - width() / 2f, predCy - height() / 2f) }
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

    /** Draws the target and the guide line. Starts the zoom when the line is short. */
    private fun updateGuide() {
        if (!isGuiding) return
        val view = binding.guideOverlay
        val target = currentTarget
        if (target == null) {
            val hint = if (scanning) R.string.hint_scan else R.string.hint_find
            view.setTarget(null, false, getString(hint))
            if (phase != Phase.IDLE) resetZoomToStart()
            return
        }
        val cx = view.width / 2f
        val cy = view.height / 2f
        val live = liveSubject
        val aimX = live?.centerX() ?: target.centerX()
        val aimY = live?.centerY() ?: target.centerY()
        // Move the phone until the live subject comes close to the center aim dot.
        val tolerance = if (live != null) {
            maxOf(10f * resources.displayMetrics.density, min(live.width(), live.height()) * 0.12f)
        } else {
            10f * resources.displayMetrics.density
        }
        val aligned = live != null && hypot(aimX - cx, aimY - cy) <= tolerance
        view.setTarget(target, aligned, "", PointF(aimX, aimY))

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
        private const val DETECT_TIMEOUT_MS = 1500L
        private const val GUIDE_SCAN_MS = 2500L
        private const val MIN_CONFIDENCE = 0.3f
        private const val DETECT_MIN_SIDE_DP = 40f
        // Size of the small luma picture used to see how far the view moved.
        private const val LUMA_W = 64
        private const val LUMA_H = 36
        // How many luma cells one frame may move, each way.
        private const val LUMA_SEARCH = 8
        private val SCENE_WORDS = listOf(
            "place", "landscape", "nature", "plant", "tree", "flower", "sky", "mountain",
            "water", "beach", "sea", "lake", "forest", "building", "outdoor", "park",
        )

        @Volatile
        private var lastDetectAt = 0L
    }
}
