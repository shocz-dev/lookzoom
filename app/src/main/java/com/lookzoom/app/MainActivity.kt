package com.lookzoom.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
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
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.lookzoom.app.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Shows the camera. The round button starts a guide with an orange rectangle
 * in the center. Move the phone until the dot is inside the rectangle. Then
 * the camera zooms in. At the top zoom the app takes one picture and stops.
 * The zoom bar sets a fixed zoom and the icon switches cameras.
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    private enum class Phase { IDLE, ZOOMING, CAPTURING }

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var isGuiding = false
    private var phase = Phase.IDLE
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var zoomAnimator: ValueAnimator? = null
    private var lastZoom = 1f
    private var highlightedPreset: TextView? = null
    private var presets: List<Pair<TextView, Float>> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var queueCapture: Runnable? = null

    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private val accelerometer: Sensor? by lazy { sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }
    private val gravity = FloatArray(3)
    private var hasGravity = false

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
                try {
                    camera = provider.bindToLifecycle(this, wanted, preview, photo)
                    imageCapture = photo
                } catch (e: Exception) {
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                    camera = provider.bindToLifecycle(this, other, preview, photo)
                    imageCapture = photo
                }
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
            if (cam != null && isGuiding) {
                hasGravity = false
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
        hasGravity = false
        lastZoom = 1f
        cancelZoomAnimation()
        cancelQueuedCapture()
        cam.cameraControl.setZoomRatio(1f)
        highlightZoom(1f)
        binding.guideOverlay.setActive(true)
        binding.guideOverlay.update(0f, 0f, getString(R.string.hint_look), false)
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        updateButton()
    }

    /** Hides the guide, stops the zoom and resets the zoom to 1x. */
    private fun endGuide() {
        isGuiding = false
        phase = Phase.IDLE
        sensorManager.unregisterListener(this)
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

    /** The dot left the rectangle. Stop the zoom in and go back to 1x. */
    private fun resetZoomToStart() {
        val cam = camera ?: return
        cancelZoomAnimation()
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

    override fun onResume() {
        super.onResume()
        if (isGuiding) {
            accelerometer?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        cancelZoomAnimation()
        cancelQueuedCapture()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val alpha = if (hasGravity) 0.15f else 1f
        for (i in 0 until 3) {
            gravity[i] += alpha * (event.values[i] - gravity[i])
        }
        hasGravity = true
        if (isGuiding) updateGuide()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Turns the gravity vector into a guide offset on the screen.
     * dirX > 0 points to the right side of the screen, dirY > 0 points down.
     * The dot shows where the phone points now. The orange rectangle is the
     * target in the center of the screen.
     */
    private fun updateGuide() {
        val gx = gravity[0] / SensorManager.GRAVITY_EARTH
        val gz = gravity[2] / SensorManager.GRAVITY_EARTH
        val dirX = (gx * GUIDE_GAIN).coerceIn(-1f, 1f)
        val dirY = (-gz * GUIDE_GAIN).coerceIn(-1f, 1f)
        val aligned = abs(dirX) <= GuideOverlayView.ALIGN_X && abs(dirY) <= GuideOverlayView.ALIGN_Y

        val hint = if (aligned) {
            getString(R.string.hint_hold)
        } else {
            val horizontal = when {
                dirX > 0f -> getString(R.string.tilt_right)
                dirX < 0f -> getString(R.string.tilt_left)
                else -> null
            }
            val vertical = when {
                dirY > 0f -> getString(R.string.look_down)
                dirY < 0f -> getString(R.string.look_up)
                else -> null
            }
            when {
                horizontal != null && vertical != null -> getString(R.string.hint_both, vertical, horizontal)
                horizontal != null -> horizontal
                vertical != null -> vertical
                else -> getString(R.string.hint_look)
            }
        }
        binding.guideOverlay.update(dirX, dirY, hint, aligned)

        when (phase) {
            Phase.IDLE -> if (aligned) startZoomIn()
            Phase.ZOOMING -> if (!aligned) resetZoomToStart()
            Phase.CAPTURING -> Unit
        }
    }

    companion object {
        private const val MAX_GUIDE_ZOOM = 4f
        private const val ZOOM_MS = 2500L
        private const val ZOOM_RESET_MS = 300L
        private const val GUIDE_GAIN = 1.6f
    }
}
