package br.com.babaeletronica.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WebSocketTest {
  @Test
  fun `calcula accept no exemplo da RFC 6455`() {
    assertEquals(
      "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
      WebSocket.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
    )
  }

  @Test
  fun `codifica quadros binarios pequenos sem mascara`() {
    assertArrayEquals(
      byteArrayOf(0x82.toByte(), 0x05, 1, 2, 3, 4, 5),
      WebSocket.binaryFrame(byteArrayOf(1, 2, 3, 4, 5)),
    )
    assertArrayEquals(byteArrayOf(0x82.toByte(), 0x00), WebSocket.binaryFrame(ByteArray(0)))
  }

  @Test
  fun `codifica comprimento de 7 e 16 bits`() {
    val p125 = ByteArray(125) { it.toByte() }
    val f125 = WebSocket.binaryFrame(p125)
    assertEquals(0x82.toByte(), f125[0])
    assertEquals(125.toByte(), f125[1])
    assertEquals(127, f125.size)

    val p126 = ByteArray(126) { it.toByte() }
    val f126 = WebSocket.binaryFrame(p126)
    assertEquals(0x82.toByte(), f126[0])
    assertEquals(126.toByte(), f126[1])
    assertEquals(0, f126[2].toInt())
    assertEquals(126, f126[3].toInt())
    assertEquals(130, f126.size)

    val p300 = ByteArray(300) { 7 }
    val f300 = WebSocket.binaryFrame(p300)
    assertEquals(126.toByte(), f300[1])
    assertEquals(1, f300[2].toInt())
    assertEquals(44, f300[3].toInt())
    assertEquals(304, f300.size)
  }

  @Test
  fun `codifica comprimento de 64 bits`() {
    val payload = ByteArray(65_536) { 1 }
    val frame = WebSocket.binaryFrame(payload)
    assertEquals(0x82.toByte(), frame[0])
    assertEquals(127.toByte(), frame[1])
    assertEquals(0, frame[2].toInt())
    assertEquals(0, frame[3].toInt())
    assertEquals(0, frame[4].toInt())
    assertEquals(0, frame[5].toInt())
    assertEquals(0, frame[6].toInt())
    assertEquals(1, frame[7].toInt())
    assertEquals(0, frame[8].toInt())
    assertEquals(0, frame[9].toInt())
    assertEquals(65_546, frame.size)
  }

  @Test
  fun `codifica ping e close`() {
    assertArrayEquals(byteArrayOf(0x89.toByte(), 0x00), WebSocket.pingFrame())
    assertArrayEquals(byteArrayOf(0x88.toByte(), 0x02, 0x03, 0xE8.toByte()), WebSocket.closeFrame())
    assertArrayEquals(byteArrayOf(0x88.toByte(), 0x00), WebSocket.closeFrame(null))
  }
}
