package com.gestaobem.babaeletronica

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10
import kotlin.math.sqrt

/** Captura PCM16 mono a 16 kHz e entrega blocos de 20 ms com o nível em dBFS. */
class AudioEngine(private val onChunk: (pcm: ByteArray, levelDb: Double) -> Unit) {
  @Volatile var ready: Boolean = false
    private set

  @Volatile private var running = false
  @Volatile private var record: AudioRecord? = null
  private var thread: Thread? = null

  fun start() {
    if (running) return
    running = true
    thread = Thread({ captureLoop() }, "baba-audio").apply { start() }
  }

  @SuppressLint("MissingPermission")
  private fun captureLoop() {
    val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minBuffer <= 0) {
      ready = false
      return
    }
    val audioRecord = try {
      AudioRecord(
        MediaRecorder.AudioSource.MIC,
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        maxOf(minBuffer, 4_096),
      )
    } catch (_: Exception) {
      ready = false
      return
    }
    if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
      audioRecord.release()
      ready = false
      return
    }
    record = audioRecord
    try {
      audioRecord.startRecording()
      ready = true
      val samples = ShortArray(CHUNK_SAMPLES)
      val bytes = ByteArray(CHUNK_SAMPLES * 2)
      while (running) {
        val count = audioRecord.read(samples, 0, samples.size)
        if (count <= 0) {
          if (count < 0) break
          continue
        }
        var sum = 0.0
        for (i in 0 until count) {
          val value = samples[i].toInt()
          sum += value.toDouble() * value
          bytes[i * 2] = (value and 0xFF).toByte()
          bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        val rms = sqrt(sum / count)
        val db = if (rms < 1e-9) -90.0 else (20.0 * log10(rms / 32768.0)).coerceIn(-90.0, 0.0)
        val chunk = if (count == CHUNK_SAMPLES) bytes.copyOf() else bytes.copyOf(count * 2)
        onChunk(chunk, db)
      }
    } catch (_: Exception) {
      // microfone tomado por outro app ou serviço encerrando
    } finally {
      ready = false
      runCatching { audioRecord.stop() }
      runCatching { audioRecord.release() }
      if (record === audioRecord) record = null
    }
  }

  fun stop() {
    running = false
    runCatching { record?.stop() }
    runCatching { thread?.join(1_500) }
    thread = null
  }

  companion object {
    const val SAMPLE_RATE = 16_000
    private const val CHUNK_SAMPLES = 320
  }
}
