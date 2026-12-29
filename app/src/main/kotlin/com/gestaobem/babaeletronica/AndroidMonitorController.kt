package com.gestaobem.babaeletronica

import android.os.Build
import br.com.babaeletronica.monitor.MonitorController
import br.com.babaeletronica.monitor.RuntimeStatus

class AndroidMonitorController(
  private val camera: CameraEngine,
  private val state: SharedRuntimeState,
) : MonitorController {
  override fun runtimeStatus(): RuntimeStatus = RuntimeStatus(
    monitoring = state.monitoring,
    cameraFacing = camera.facing,
    torch = camera.torchOn,
    soundLevelDb = state.soundLevelDb,
    cameraReady = camera.ready,
    microphoneReady = state.microphoneReady,
    batteryPercent = state.batteryPercent,
    charging = state.charging,
    deviceName = deviceName(),
    version = AppInfo.VERSION,
  )

  override fun setTorch(on: Boolean): Boolean = camera.setTorch(on)

  override fun setCamera(facing: String): String = camera.switchCamera(facing)

  private fun deviceName(): String = if (Build.MODEL == "SM-G9650") "Galaxy S9+" else (Build.MODEL ?: "Android")
}
