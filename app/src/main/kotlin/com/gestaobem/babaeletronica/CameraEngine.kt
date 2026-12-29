package com.gestaobem.babaeletronica

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.Camera
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.OrientationEventListener
import br.com.babaeletronica.monitor.rotateNv21
import br.com.babaeletronica.monitor.sampleLumaGrid
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Câmera traseira/frontal em segundo plano usando a API android.hardware.Camera.
 * Produz JPEGs a ~9 fps para o stream MJPEG e uma grade de luma para movimento.
 */
class CameraEngine(
  context: Context,
  private val onFrame: (jpeg: ByteArray, grid: FloatArray) -> Unit,
) {
  @Volatile var facing: String = "back"
    private set
  @Volatile var torchOn: Boolean = false
    private set
  @Volatile var ready: Boolean = false
    private set
  @Volatile var lastError: String? = null
    private set

  @Volatile private var running = false
  @Volatile private var deviceRotation = 0
  @Volatile private var motionResetPending = true

  private val handlerThread = HandlerThread("baba-camera").apply { start() }
  private val handler = Handler(handlerThread.looper)
  private val orientationListener = object : OrientationEventListener(context) {
    override fun onOrientationChanged(orientation: Int) {
      if (orientation == ORIENTATION_UNKNOWN) return
      val snapped = ((orientation + 45) / 90 * 90) % 360
      if (snapped != deviceRotation) {
        deviceRotation = snapped
        handler.post { motionResetPending = true }
      }
    }
  }
  private val retryRunnable = Runnable {
    if (running && !ready) openCameraLocked()
  }

  private var camera: Camera? = null
  private var cameraInfo: Camera.CameraInfo? = null
  private var surfaceTexture: SurfaceTexture? = null
  private var previewWidth = 640
  private var previewHeight = 480
  private var lastFrameAt = 0L

  fun start(initialFacing: String = "back") {
    if (running) return
    facing = initialFacing
    running = true
    runCatching { orientationListener.enable() }
    handler.post { if (running) openCameraLocked() }
  }

  fun stop() {
    if (!running) return
    running = false
    runCatching { orientationListener.disable() }
    handler.removeCallbacksAndMessages(null)
    val latch = CountDownLatch(1)
    if (handler.post {
        releaseCameraLocked()
        ready = false
        torchOn = false
        latch.countDown()
      }
    ) {
      runCatching { latch.await(2, TimeUnit.SECONDS) }
    }
    handlerThread.quitSafely()
  }

  /** Deve ser chamado no fio da câmera logo após [onFrame]; reinicia a referência de movimento. */
  fun consumeMotionReset(): Boolean {
    val value = motionResetPending
    motionResetPending = false
    return value
  }

  fun setTorch(on: Boolean): Boolean {
    if (!running) {
      torchOn = false
      return false
    }
    val latch = CountDownLatch(1)
    val posted = handler.post {
      try {
        applyTorchLocked(on)
      } finally {
        latch.countDown()
      }
    }
    if (posted) runCatching { latch.await(3, TimeUnit.SECONDS) }
    return torchOn
  }

  fun switchCamera(newFacing: String): String {
    if (newFacing != "front" && newFacing != "back") return facing
    if (newFacing == facing && ready) return facing
    if (!running) return facing
    val latch = CountDownLatch(1)
    val posted = handler.post {
      try {
        val previous = facing
        if (!(newFacing == previous && ready)) {
          facing = newFacing
          torchOn = false
          motionResetPending = true
          val opened = openCameraLocked()
          if (!opened && previous != newFacing) {
            facing = previous
            motionResetPending = true
            openCameraLocked()
          }
        }
      } finally {
        latch.countDown()
      }
    }
    if (posted) runCatching { latch.await(6, TimeUnit.SECONDS) }
    return facing
  }

  private fun openCameraLocked(): Boolean {
    handler.removeCallbacks(retryRunnable)
    releaseCameraLocked()
    ready = false
    cameraInfo = null
    lastFrameAt = 0L
    motionResetPending = true
    torchOn = if (facing == "back") torchOn else false

    val cameraId = findCameraId(facing)
    if (cameraId == null) {
      lastError = "Câmera ${if (facing == "front") "frontal" else "traseira"} não encontrada."
      scheduleRetry()
      return false
    }
    return try {
      val info = Camera.CameraInfo()
      Camera.getCameraInfo(cameraId, info)
      val opened = Camera.open(cameraId)
      camera = opened
      cameraInfo = info

      val params = opened.parameters
      val size = choosePreviewSize(params.supportedPreviewSizes)
      previewWidth = size.width
      previewHeight = size.height
      params.setPreviewSize(previewWidth, previewHeight)
      params.previewFormat = ImageFormat.NV21
      val focusModes = params.supportedFocusModes
      if (focusModes != null) {
        val mode = when {
          focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) -> Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
          focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) -> Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
          else -> null
        }
        if (mode != null) params.focusMode = mode
      }
      val flashModes = params.supportedFlashModes
      val canTorch = info.facing == Camera.CameraInfo.CAMERA_FACING_BACK &&
        flashModes != null && flashModes.contains(Camera.Parameters.FLASH_MODE_TORCH)
      if (torchOn && canTorch) {
        params.flashMode = Camera.Parameters.FLASH_MODE_TORCH
      } else {
        torchOn = false
        if (flashModes != null && flashModes.contains(Camera.Parameters.FLASH_MODE_OFF)) {
          params.flashMode = Camera.Parameters.FLASH_MODE_OFF
        }
      }
      opened.parameters = params

      val bufferSize = previewWidth * previewHeight * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8
      opened.setPreviewCallbackWithBuffer { data, cam ->
        if (data != null) {
          try {
            handleFrameLocked(data)
          } catch (_: Throwable) {
            // um quadro defeituoso não pode derrubar o preview
          } finally {
            runCatching { cam.addCallbackBuffer(data) }
          }
        }
      }
      repeat(3) { opened.addCallbackBuffer(ByteArray(bufferSize)) }

      val texture = SurfaceTexture(0)
      texture.setDefaultBufferSize(previewWidth, previewHeight)
      surfaceTexture = texture
      opened.setPreviewTexture(texture)
      opened.startPreview()
      ready = true
      lastError = null
      true
    } catch (e: Exception) {
      lastError = e.message ?: e.javaClass.simpleName
      releaseCameraLocked()
      ready = false
      torchOn = false
      scheduleRetry()
      false
    }
  }

  private fun handleFrameLocked(data: ByteArray) {
    val now = SystemClock.elapsedRealtime()
    if (now - lastFrameAt < FRAME_INTERVAL_MS) return
    lastFrameAt = now
    val info = cameraInfo ?: return

    val grid = sampleLumaGrid(data, previewWidth, previewHeight)
    val isFront = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
    val mirror = isFront
    val rotation = if (isFront) {
      (info.orientation + deviceRotation) % 360
    } else {
      (info.orientation - deviceRotation + 360) % 360
    }
    val rotated = rotateNv21(data, previewWidth, previewHeight, rotation, mirror)
    val yuv = YuvImage(rotated.bytes, ImageFormat.NV21, rotated.width, rotated.height, null)
    val out = ByteArrayOutputStream(64 * 1024)
    if (!yuv.compressToJpeg(Rect(0, 0, rotated.width, rotated.height), JPEG_QUALITY, out)) return
    onFrame(out.toByteArray(), grid)
  }

  private fun applyTorchLocked(on: Boolean) {
    val opened = camera
    if (opened == null || (on && facing != "back")) {
      torchOn = false
      return
    }
    try {
      val params = opened.parameters
      val flashModes = params.supportedFlashModes
      if (on && (flashModes == null || !flashModes.contains(Camera.Parameters.FLASH_MODE_TORCH))) {
        torchOn = false
        return
      }
      params.flashMode = if (on) Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
      opened.parameters = params
      torchOn = on
      motionResetPending = true
    } catch (e: Exception) {
      torchOn = false
      lastError = e.message ?: e.javaClass.simpleName
    }
  }

  private fun scheduleRetry() {
    handler.removeCallbacks(retryRunnable)
    handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
  }

  private fun releaseCameraLocked() {
    val opened = camera
    camera = null
    if (opened != null) {
      runCatching { opened.setPreviewCallbackWithBuffer(null) }
      runCatching { opened.stopPreview() }
      runCatching { opened.release() }
    }
    val texture = surfaceTexture
    surfaceTexture = null
    runCatching { texture?.release() }
  }

  private fun findCameraId(desiredFacing: String): Int? {
    val want = if (desiredFacing == "front") Camera.CameraInfo.CAMERA_FACING_FRONT else Camera.CameraInfo.CAMERA_FACING_BACK
    val count = runCatching { Camera.getNumberOfCameras() }.getOrDefault(0)
    for (id in 0 until count) {
      val info = Camera.CameraInfo()
      Camera.getCameraInfo(id, info)
      if (info.facing == want) return id
    }
    return null
  }

  private fun choosePreviewSize(supported: List<Camera.Size>?): PreviewSize {
    if (supported.isNullOrEmpty()) return PreviewSize(640, 480)
    val chosen = supported.firstOrNull { it.width == 640 && it.height == 480 }
      ?: supported.firstOrNull { it.width == 1280 && it.height == 720 }
      ?: supported.filter { it.width in 320..960 && abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.08 }
        .minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
      ?: supported.minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
    return if (chosen == null) PreviewSize(640, 480) else PreviewSize(chosen.width, chosen.height)
  }

  private data class PreviewSize(val width: Int, val height: Int)

  companion object {
    private const val FRAME_INTERVAL_MS = 110L
    private const val JPEG_QUALITY = 72
    private const val RETRY_DELAY_MS = 5_000L
  }
}
