package br.com.babaeletronica.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AudioBufferTest {
  @Test
  fun `le bytes na ordem e avanca o cursor`() {
    val buffer = AudioBuffer(capacityBytes = 16)
    buffer.write("abcdefghij".toByteArray())
    assertEquals(10L, buffer.latestOffset())
    val first = buffer.readFrom(0, 4)!!
    assertArrayEquals("abcd".toByteArray(), first.data)
    assertEquals(4L, first.nextOffset)
    val rest = buffer.readFrom(first.nextOffset, 100)!!
    assertArrayEquals("efghij".toByteArray(), rest.data)
    assertEquals(10L, rest.nextOffset)
    assertNull(buffer.readFrom(rest.nextOffset, 10))
  }

  @Test
  fun `da a volta no buffer circular e descarta o que foi sobrescrito`() {
    val buffer = AudioBuffer(capacityBytes = 8)
    buffer.write("abcdef".toByteArray())
    assertEquals("ab", String(buffer.readFrom(0, 2)!!.data))
    buffer.write("ghijk".toByteArray())
    assertEquals(11L, buffer.latestOffset())
    val chunk = buffer.readFrom(2, 100)!!
    assertArrayEquals("defghijk".toByteArray(), chunk.data)
    assertEquals(11L, chunk.nextOffset)
    val partial = buffer.readFrom(5, 4)!!
    assertArrayEquals("fghi".toByteArray(), partial.data)
    assertEquals(9L, partial.nextOffset)
  }

  @Test
  fun `escrita maior que a capacidade mantem apenas o final`() {
    val buffer = AudioBuffer(capacityBytes = 4)
    buffer.write("abcdefgh".toByteArray())
    assertEquals(8L, buffer.latestOffset())
    assertArrayEquals("efgh".toByteArray(), buffer.readFrom(0, 10)!!.data)
  }

  @Test
  fun `espera acorda quando chega audio`() {
    val buffer = AudioBuffer(capacityBytes = 32)
    val pool = Executors.newSingleThreadExecutor()
    val waiter = pool.submit<Long> { buffer.waitForData(0, 2_000) }
    Thread.sleep(80)
    assertTrue(!waiter.isDone)
    buffer.write(byteArrayOf(1, 2, 3, 4))
    assertEquals(4L, waiter.get(2, TimeUnit.SECONDS))
    pool.shutdownNow()
  }

  @Test
  fun `espera retorna por timeout e por close`() {
    val buffer = AudioBuffer(capacityBytes = 8)
    assertTrue(buffer.waitForData(0, 50) == 0L)
    val pool = Executors.newSingleThreadExecutor()
    val waiter = pool.submit<Long> { buffer.waitForData(0, 5_000) }
    Thread.sleep(80)
    buffer.close()
    assertEquals(-1L, waiter.get(2, TimeUnit.SECONDS))
    pool.shutdownNow()
  }

  @Test
  fun `close impede novas leituras e escritas`() {
    val buffer = AudioBuffer(capacityBytes = 8)
    buffer.write(byteArrayOf(1, 2))
    buffer.close()
    buffer.write(byteArrayOf(3, 4))
    assertNull(buffer.readFrom(0, 4))
    assertEquals(2L, buffer.latestOffset())
  }
}
