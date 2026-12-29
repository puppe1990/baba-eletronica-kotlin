package br.com.babaeletronica.monitor

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.round

sealed interface DetectorSignal {
  val atMs: Long
  val peak: Double

  data class Started(override val atMs: Long, override val peak: Double) : DetectorSignal

  data class Ended(override val atMs: Long, override val peak: Double) : DetectorSignal
}

object SoundLevel {
  const val FLOOR_DB = -90.0

  /** RMS em dBFS (0 dB = fundo de escala, -90 dB = silêncio). */
  fun dbFromPcm16(samples: ShortArray, count: Int = samples.size): Double {
    if (count <= 0) return FLOOR_DB
    var sum = 0.0
    for (i in 0 until count) {
      val v = samples[i].toDouble()
      sum += v * v
    }
    val rms = kotlin.math.sqrt(sum / count)
    if (rms < 1e-9) return FLOOR_DB
    return (20.0 * log10(rms / 32768.0)).coerceIn(FLOOR_DB, 0.0)
  }

  /** Escala de exibição: -60 dBFS vira 0% e 0 dBFS vira 100%. */
  fun levelPercent(db: Double): Double = ((db + 60.0) / 60.0 * 100.0).coerceIn(0.0, 100.0)

  /** Sensibilidade 0..100 -> limiar de disparo entre -12 dBFS e -48 dBFS. */
  fun thresholdDbForSensitivity(sensitivity: Int): Double =
    -12.0 - 0.36 * sensitivity.coerceIn(MonitorSettings.MIN_SENSITIVITY, MonitorSettings.MAX_SENSITIVITY)
}

class SoundDetector(
  thresholdDb: Double,
  private val triggerMs: Long = 300,
  private val releaseMs: Long = 1_500,
  private val hysteresisDb: Double = 3.0,
) {
  var thresholdDb: Double = thresholdDb
    private set
  var isActive: Boolean = false
    private set

  private var aboveSince: Long? = null
  private var releaseSince: Long? = null
  private var peak: Double = SoundLevel.FLOOR_DB

  fun updateThreshold(thresholdDb: Double) {
    this.thresholdDb = thresholdDb
  }

  fun onSample(levelDb: Double, nowMs: Long): DetectorSignal? {
    if (!isActive) {
      if (levelDb >= thresholdDb) {
        val since = aboveSince
        if (since == null) {
          aboveSince = nowMs
          peak = levelDb
        } else if (levelDb > peak) {
          peak = levelDb
        }
        if (nowMs - (aboveSince ?: nowMs) >= triggerMs) {
          isActive = true
          releaseSince = null
          return DetectorSignal.Started(atMs = aboveSince ?: nowMs, peak = peak)
        }
      } else {
        aboveSince = null
        peak = SoundLevel.FLOOR_DB
      }
      return null
    }

    if (levelDb > peak) peak = levelDb
    if (levelDb < thresholdDb - hysteresisDb) {
      val since = releaseSince
      if (since == null) {
        releaseSince = nowMs
      } else if (nowMs - since >= releaseMs) {
        val endedAt = since
        val endedPeak = peak
        clear()
        return DetectorSignal.Ended(atMs = endedAt, peak = endedPeak)
      }
    } else {
      releaseSince = null
    }
    return null
  }

  fun reset(nowMs: Long): DetectorSignal? {
    if (!isActive) {
      aboveSince = null
      releaseSince = null
      peak = SoundLevel.FLOOR_DB
      return null
    }
    val endedPeak = peak
    clear()
    return DetectorSignal.Ended(atMs = nowMs, peak = endedPeak)
  }

  private fun clear() {
    isActive = false
    aboveSince = null
    releaseSince = null
    peak = SoundLevel.FLOOR_DB
  }
}

/**
 * Detecta movimento comparando quadros da grade de luma. O pico reportado é a
 * porcentagem máxima de células que mudaram durante o evento.
 */
class MotionDetector(
  sensitivity: Int,
  private val triggerFrames: Int = 2,
  private val releaseMs: Long = 2_000,
  private val pixelDelta: Double = 16.0,
) {
  var sensitivity: Int = sensitivity.coerceIn(MonitorSettings.MIN_SENSITIVITY, MonitorSettings.MAX_SENSITIVITY)
    private set
  var isActive: Boolean = false
    private set

  private var previous: FloatArray? = null
  private var pendingCount = 0
  private var firstMotionAt: Long? = null
  private var quietSince: Long? = null
  private var peakFraction = 0.0

  val thresholdFraction: Double
    get() = thresholdFraction(sensitivity)

  fun updateSensitivity(sensitivity: Int) {
    this.sensitivity = sensitivity.coerceIn(MonitorSettings.MIN_SENSITIVITY, MonitorSettings.MAX_SENSITIVITY)
  }

  fun onGrid(grid: FloatArray, nowMs: Long): DetectorSignal? {
    require(grid.isNotEmpty()) { "A grade de luma não pode ser vazia." }
    val last = previous
    previous = grid.copyOf()
    if (last == null || last.size != grid.size) return null

    var changed = 0
    for (i in grid.indices) {
      if (abs(grid[i] - last[i]) > pixelDelta) changed++
    }
    val fraction = changed.toDouble() / grid.size
    val threshold = thresholdFraction

    if (!isActive) {
      if (fraction >= threshold) {
        if (pendingCount == 0) {
          firstMotionAt = nowMs
          peakFraction = fraction
        } else if (fraction > peakFraction) {
          peakFraction = fraction
        }
        pendingCount++
        if (pendingCount >= triggerFrames) {
          val startedAt = firstMotionAt ?: nowMs
          isActive = true
          pendingCount = 0
          firstMotionAt = null
          quietSince = null
          return DetectorSignal.Started(atMs = startedAt, peak = peakPercent())
        }
      } else {
        pendingCount = 0
        firstMotionAt = null
        peakFraction = 0.0
      }
      return null
    }

    if (fraction > peakFraction) peakFraction = fraction
    if (fraction >= threshold) {
      quietSince = null
    } else {
      val since = quietSince
      if (since == null) {
        quietSince = nowMs
      } else if (nowMs - since >= releaseMs) {
        val endedAt = since
        val endedPeak = peakPercent()
        clear()
        return DetectorSignal.Ended(atMs = endedAt, peak = endedPeak)
      }
    }
    return null
  }

  fun reset(nowMs: Long): DetectorSignal? {
    val wasActive = isActive
    val endedPeak = peakPercent()
    clear()
    return if (wasActive) DetectorSignal.Ended(atMs = nowMs, peak = endedPeak) else null
  }

  private fun peakPercent(): Double = round(peakFraction * 10_000.0) / 100.0

  private fun clear() {
    isActive = false
    previous = null
    pendingCount = 0
    firstMotionAt = null
    quietSince = null
    peakFraction = 0.0
  }

  companion object {
    const val GRID_WIDTH = 32
    const val GRID_HEIGHT = 24

    /** Sensibilidade 0..100 -> fração mínima de células alteradas (60% até 2%). */
    fun thresholdFraction(sensitivity: Int): Double {
      val s = sensitivity.coerceIn(MonitorSettings.MIN_SENSITIVITY, MonitorSettings.MAX_SENSITIVITY)
      return max(0.02, 0.60 - 0.0058 * s)
    }
  }
}
