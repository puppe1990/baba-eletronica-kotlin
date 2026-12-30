package com.gestaobem.babaeletronica

import br.com.babaeletronica.monitor.FrameHub
import br.com.babaeletronica.monitor.MonitorController
import br.com.babaeletronica.monitor.RuntimeStatus

object AppInfo {
  const val VERSION = "1.0.1"
}

/** Estado compartilhado entre os fios de captura e o controlador HTTP. */
class SharedRuntimeState {
  @Volatile var monitoring: Boolean = false
  @Volatile var microphoneReady: Boolean = false
  @Volatile var soundLevelDb: Double = -90.0
  @Volatile var batteryPercent: Int? = null
  @Volatile var charging: Boolean? = null
}

/** Ponte em memória entre o serviço em primeiro plano e a Activity. */
object MonitorRuntime {
  data class UiState(
    val serviceAlive: Boolean = false,
    val starting: Boolean = false,
    val error: String? = null,
    val url: String? = null,
    val pin: String? = null,
    val status: RuntimeStatus? = null,
  )

  @Volatile var ui: UiState = UiState()
  @Volatile var frames: FrameHub? = null
  @Volatile var controller: MonitorController? = null

  fun latestFrame(): FrameHub.Frame? = frames?.latest()
}
