package com.lookzoom.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.lookzoom.app.databinding.ActivityMainBinding
import kotlin.math.abs
import kotlin.math.min

/**
 * Shows the camera. The round button starts a guide that points where to aim
 * the phone (yellow box, dashed line, center crosshair) and zooms the camera
 * in and out. The zoom bar sets a fixed zoom and the icon switches cameras.
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var isGuiding = false
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var zoomAnimator: ValueAnimator? = null
    private var lastZoom = 1f
    private var highlightedPreset: TextView? = null
    private var presets: List<Pair<TextView, Float>> = emptyList()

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
            isGuiding -> stopGuide()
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
        zoomAnimator?.cancel()
        zoomAnimator = null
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
        updateButton()
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }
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
                    provider.bindToLifecycle(this, wanted, preview)
                } catch (e: Exception) {
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                    provider.bindToLifecycle(this, other, preview)
                }
            } catch (e: Exception) {
                camera = null
                Toast.makeText(this, R.string.camera_error, Toast.LENGTH_LONG).show()
            }
            configureZoomControls()
            val cam = camera
            if (cam != null && isGuiding) {
                hasGravity = false
                startZoomLoop(cam)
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
        hasGravity = false
        lastZoom = 1f
        binding.guideOverlay.setActive(true)
        binding.guideOverlay.update(0f, 0f, getString(R.string.hint_center), true)
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        startZoomLoop(cam)
        updateButton()
    }

    private fun stopGuide() {
        isGuiding = false
        sensorManager.unregisterListener(this)
        zoomAnimator?.cancel()
        zoomAnimator = null
        lastZoom = 1f
        camera?.cameraControl?.setZoomRatio(1f)
        binding.guideOverlay.setActive(false)
        highlightZoom(1f)
        updateButton()
    }

    private fun startZoomLoop(cam: Camera) {
        zoomAnimator?.cancel()
        val info = cam.cameraInfo.zoomState.value
        val minZoom = info?.minZoomRatio ?: 1f
        val maxZoom = min(info?.maxZoomRatio ?: 1f, MAX_GUIDE_ZOOM)
        val lowZoom = maxOf(1f, minZoom)
        if (maxZoom <= lowZoom + 0.01f) {
            highlightZoom(lowZoom)
            return
        }
        zoomAnimator = ValueAnimator.ofFloat(lowZoom, maxZoom).apply {
            duration = ZOOM_HALF_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animator ->
                val zoom = animator.animatedValue as Float
                if (abs(zoom - lastZoom) < 0.01f) return@addUpdateListener
                lastZoom = zoom
                cam.cameraControl.setZoomRatio(zoom)
                highlightZoom(zoom)
            }
            start()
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
        zoomAnimator?.cancel()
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
     * The box shows the way to move the phone to put it on the crosshair.
     */
    private fun updateGuide() {
        val gx = gravity[0] / SensorManager.GRAVITY_EARTH
        val gz = gravity[2] / SensorManager.GRAVITY_EARTH
        val dirX = (gx * GUIDE_GAIN).coerceIn(-1f, 1f)
        val dirY = (-gz * GUIDE_GAIN).coerceIn(-1f, 1f)

        val horizontal = when {
            dirX > DEAD_ZONE -> getString(R.string.tilt_right)
            dirX < -DEAD_ZONE -> getString(R.string.tilt_left)
            else -> null
        }
        val vertical = when {
            dirY > DEAD_ZONE -> getString(R.string.look_down)
            dirY < -DEAD_ZONE -> getString(R.string.look_up)
            else -> null
        }
        val hint = when {
            horizontal != null && vertical != null -> getString(R.string.hint_both, vertical, horizontal)
            horizontal != null -> horizontal
            vertical != null -> vertical
            else -> getString(R.string.hint_center)
        }
        binding.guideOverlay.update(dirX, dirY, hint, horizontal == null && vertical == null)
    }

    companion object {
        private const val MAX_GUIDE_ZOOM = 4f
        private const val ZOOM_HALF_CYCLE_MS = 3000L
        private const val GUIDE_GAIN = 1.6f
        private const val DEAD_ZONE = 0.12f
    }
}
