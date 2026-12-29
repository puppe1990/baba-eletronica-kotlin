package br.com.babaeletronica.monitor

import java.security.MessageDigest
import java.util.Base64

/** Frames do lado servidor (sem máscara) para o WebSocket de áudio. */
object WebSocket {
  private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
  private const val OPCODE_BINARY = 0x2
  private const val OPCODE_CLOSE = 0x8
  private const val OPCODE_PING = 0x9

  fun acceptKey(clientKey: String): String {
    val digest = MessageDigest.getInstance("SHA-1").digest((clientKey + GUID).toByteArray(Charsets.US_ASCII))
    return Base64.getEncoder().encodeToString(digest)
  }

  fun binaryFrame(payload: ByteArray): ByteArray = encodeFrame(OPCODE_BINARY, payload)

  fun pingFrame(): ByteArray = encodeFrame(OPCODE_PING, ByteArray(0))

  fun closeFrame(code: Int? = 1000): ByteArray {
    val payload = if (code == null) {
      ByteArray(0)
    } else {
      byteArrayOf(((code shr 8) and 0xFF).toByte(), (code and 0xFF).toByte())
    }
    return encodeFrame(OPCODE_CLOSE, payload)
  }

  private fun encodeFrame(opcode: Int, payload: ByteArray): ByteArray {
    val length = payload.size
    val header = when {
      length < 126 -> byteArrayOf((0x80 or opcode).toByte(), length.toByte())
      length <= 0xFFFF -> byteArrayOf(
        (0x80 or opcode).toByte(),
        126,
        ((length shr 8) and 0xFF).toByte(),
        (length and 0xFF).toByte(),
      )
      else -> {
        val bytes = ByteArray(10)
        bytes[0] = (0x80 or opcode).toByte()
        bytes[1] = 127
        for (i in 0 until 8) {
          bytes[2 + i] = ((length.toLong() shr (8 * (7 - i))) and 0xFF).toByte()
        }
        bytes
      }
    }
    return header + payload
  }
}
