package br.com.babaeletronica.monitor

/**
 * Orquestra os detectores de som e movimento, grava eventos no SQLite e salva
 * um snapshot JPEG no início de cada evento.
 */
class EventCoordinator(
  private val store: MonitorStore,
  private val snapshots: SnapshotStore,
  initialSettings: MonitorSettings = MonitorSettings(),
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val latestFrame: () -> ByteArray? = { null },
  private val maxEvents: Int = MonitorStore.MAX_EVENTS,
) {
  data class ActiveEvent(val id: Long, val type: EventType, val startedAt: Long, val peak: Double)

  private var currentSettings: MonitorSettings = initialSettings.validated()
  private val soundDetector = SoundDetector(SoundLevel.thresholdDbForSensitivity(currentSettings.soundSensitivity))
  private val motionDetector = MotionDetector(currentSettings.motionSensitivity)
  private var soundEvent: ActiveEvent? = null
  private var motionEvent: ActiveEvent? = null

  val settings: MonitorSettings
    @Synchronized get() = currentSettings

  @Synchronized
  fun onSoundLevel(levelDb: Double) {
    if (!currentSettings.soundDetection) return
    handleSound(soundDetector.onSample(levelDb, clock()))
  }

  @Synchronized
  fun onMotionGrid(grid: FloatArray) {
    if (!currentSettings.motionDetection) return
    handleMotion(motionDetector.onGrid(grid, clock()))
  }

  @Synchronized
  fun applySettings(newSettings: MonitorSettings) {
    val valid = newSettings.validated()
    if (!valid.soundDetection) handleSound(soundDetector.reset(clock()))
    if (!valid.motionDetection) handleMotion(motionDetector.reset(clock()))
    currentSettings = valid
    soundDetector.updateThreshold(SoundLevel.thresholdDbForSensitivity(valid.soundSensitivity))
    motionDetector.updateSensitivity(valid.motionSensitivity)
  }

  @Synchronized
  fun resetMotion() {
    handleMotion(motionDetector.reset(clock()))
  }

  @Synchronized
  fun resetSound() {
    handleSound(soundDetector.reset(clock()))
  }

  @Synchronized
  fun activeEvents(): List<ActiveEvent> = listOfNotNull(soundEvent, motionEvent)

  @Synchronized
  fun close() {
    val now = clock()
    handleSound(soundDetector.reset(now))
    handleMotion(motionDetector.reset(now))
  }

  private fun handleSound(signal: DetectorSignal?) {
    when (signal) {
      is DetectorSignal.Started -> if (soundEvent == null) soundEvent = open(EventType.SOUND, signal)
      is DetectorSignal.Ended -> {
        val active = soundEvent
        if (active != null) {
          store.finishEvent(active.id, signal.atMs, signal.peak)
          soundEvent = null
        }
      }
      null -> Unit
    }
  }

  private fun handleMotion(signal: DetectorSignal?) {
    when (signal) {
      is DetectorSignal.Started -> if (motionEvent == null) motionEvent = open(EventType.MOTION, signal)
      is DetectorSignal.Ended -> {
        val active = motionEvent
        if (active != null) {
          store.finishEvent(active.id, signal.atMs, signal.peak)
          motionEvent = null
        }
      }
      null -> Unit
    }
  }

  private fun open(type: EventType, signal: DetectorSignal.Started): ActiveEvent {
    val snapshot = runCatching { latestFrame() }.getOrNull()?.let { jpeg ->
      runCatching { snapshots.save(type, signal.atMs, jpeg) }.getOrNull()
    }
    val id = store.startEvent(type, signal.atMs, signal.peak, snapshot)
    store.pruneEvents(maxEvents.coerceAtLeast(1)).forEach { name ->
      runCatching { snapshots.delete(name) }
    }
    return ActiveEvent(id, type, signal.atMs, signal.peak)
  }
}
