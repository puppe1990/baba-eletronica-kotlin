package br.com.babaeletronica.monitor

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Buffer circular de PCM16 little-endian compartilhado entre a captura de áudio
 * e os clientes WebSocket. Cursos são offsets absolutos em bytes.
 */
class AudioBuffer(
  val sampleRate: Int = 16_000,
  val capacityBytes: Int = sampleRate * 2 * 4,
) {
  init {
    require(capacityBytes > 0) { "Capacidade inválida." }
  }

  private val lock = ReentrantLock()
  private val changed = lock.newCondition()
  private val ring = ByteArray(capacityBytes)
  private var totalWritten = 0L
  private var closed = false

  fun write(data: ByteArray, length: Int = data.size) {
    require(length in 0..data.size) { "Comprimento inválido." }
    if (length == 0) return
    lock.withLock {
      if (closed) return
      val kept = minOf(length, capacityBytes)
      val startInData = length - kept
      val startOffset = totalWritten + startInData
      var pos = (startOffset % capacityBytes).toInt()
      var remaining = kept
      var src = startInData
      while (remaining > 0) {
        val chunk = minOf(remaining, capacityBytes - pos)
        System.arraycopy(data, src, ring, pos, chunk)
        pos = (pos + chunk) % capacityBytes
        src += chunk
        remaining -= chunk
      }
      totalWritten += length
      changed.signalAll()
    }
  }

  fun latestOffset(): Long = lock.withLock { totalWritten }

  /**
   * Bloqueia até existir byte além de [offset] ou estourar [timeoutMs].
   * Retorna o offset final escrito, ou -1 se o buffer foi fechado.
   */
  fun waitForData(offset: Long, timeoutMs: Long): Long = lock.withLock {
    if (closed) return -1
    if (totalWritten > offset || timeoutMs <= 0) return totalWritten
    var remainingNanos = timeoutMs * 1_000_000L
    while (!closed && totalWritten <= offset && remainingNanos > 0) {
      remainingNanos = changed.awaitNanos(remainingNanos)
    }
    return if (closed) -1 else totalWritten
  }

  /** Lê até [maxBytes] a partir de [offset]; se foi sobrescrito, pula para o mais antigo. */
  fun readFrom(offset: Long, maxBytes: Int): Chunk? = lock.withLock {
    if (closed || maxBytes <= 0) return null
    val end = totalWritten
    val oldest = maxOf(0L, end - capacityBytes)
    val start = maxOf(offset, oldest)
    if (start >= end) return null
    val count = minOf(maxBytes.toLong(), end - start).toInt()
    val out = ByteArray(count)
    var pos = (start % capacityBytes).toInt()
    var copied = 0
    while (copied < count) {
      val chunk = minOf(count - copied, capacityBytes - pos)
      System.arraycopy(ring, pos, out, copied, chunk)
      pos = (pos + chunk) % capacityBytes
      copied += chunk
    }
    Chunk(out, start + count)
  }

  fun close() {
    lock.withLock {
      closed = true
      changed.signalAll()
    }
  }

  data class Chunk(val data: ByteArray, val nextOffset: Long)
}

/** Último quadro JPEG publicado pela câmera; clientes MJPEG aguardam novidades. */
class FrameHub {
  private val lock = ReentrantLock()
  private val changed = lock.newCondition()
  private var sequence = 0L
  private var frame: ByteArray? = null
  private var closed = false

  fun publish(jpeg: ByteArray) {
    lock.withLock {
      if (closed) return
      frame = jpeg
      sequence++
      changed.signalAll()
    }
  }

  fun latest(): Frame? = lock.withLock {
    val jpeg = frame ?: return null
    Frame(sequence, jpeg)
  }

  fun awaitFrame(afterSequence: Long, timeoutMs: Long): Frame? = lock.withLock {
    if (closed) return null
    var remainingNanos = timeoutMs * 1_000_000L
    while (!closed && (frame == null || sequence <= afterSequence)) {
      if (remainingNanos <= 0) return null
      remainingNanos = changed.awaitNanos(remainingNanos)
    }
    if (closed) return null
    val jpeg = frame ?: return null
    Frame(sequence, jpeg)
  }

  fun close() {
    lock.withLock {
      closed = true
      changed.signalAll()
    }
  }

  data class Frame(val sequence: Long, val jpeg: ByteArray)
}
