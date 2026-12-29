package br.com.babaeletronica.monitor

enum class EventType(val wire: String) {
  SOUND("sound"),
  MOTION("motion");

  companion object {
    fun fromWire(value: String): EventType? = entries.firstOrNull { it.wire == value }
  }
}

data class MonitorEvent(
  val id: Long,
  val type: EventType,
  val startedAt: Long,
  val endedAt: Long?,
  val peak: Double,
  val snapshot: String?,
) {
  val durationMs: Long?
    get() = endedAt?.let { (it - startedAt).coerceAtLeast(0) }
}

data class MonitorSettings(
  val soundDetection: Boolean = true,
  val motionDetection: Boolean = true,
  val soundSensitivity: Int = DEFAULT_SOUND_SENSITIVITY,
  val motionSensitivity: Int = DEFAULT_MOTION_SENSITIVITY,
  val soundAlert: Boolean = true,
  val motionAlert: Boolean = false,
) {
  fun validated(): MonitorSettings = copy(
    soundSensitivity = soundSensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
    motionSensitivity = motionSensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
  )

  fun toPublicMap(): Map<String, Any> = linkedMapOf(
    "soundDetection" to soundDetection,
    "motionDetection" to motionDetection,
    "soundSensitivity" to soundSensitivity,
    "motionSensitivity" to motionSensitivity,
    "soundAlert" to soundAlert,
    "motionAlert" to motionAlert,
  )

  companion object {
    const val MIN_SENSITIVITY = 0
    const val MAX_SENSITIVITY = 100
    const val DEFAULT_SOUND_SENSITIVITY = 35
    const val DEFAULT_MOTION_SENSITIVITY = 50
  }
}

data class RuntimeStatus(
  val monitoring: Boolean = true,
  val cameraFacing: String = "back",
  val torch: Boolean = false,
  val soundLevelDb: Double = -90.0,
  val cameraReady: Boolean = true,
  val microphoneReady: Boolean = true,
  val batteryPercent: Int? = null,
  val charging: Boolean? = null,
  val deviceName: String = "Android",
  val version: String = "1.0.0",
)
