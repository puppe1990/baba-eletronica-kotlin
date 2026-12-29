package br.com.babaeletronica.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FrameHubTest {
  @Test
  fun `publica quadros e incrementa sequencia`() {
    val hub = FrameHub()
    assertNull(hub.latest())
    hub.publish(byteArrayOf(1, 2, 3))
    val first = hub.latest()
    assertNotNull(first)
    assertEquals(1L, first!!.sequence)
    assertArrayEquals(byteArrayOf(1, 2, 3), first.jpeg)
    hub.publish(byteArrayOf(4, 5))
    assertEquals(2L, hub.latest()!!.sequence)
    assertArrayEquals(byteArrayOf(4, 5), hub.latest()!!.jpeg)
  }

  @Test
  fun `aguarda um quadro mais novo que o ultimo visto`() {
    val hub = FrameHub()
    hub.publish(byteArrayOf(1))
    val pool = Executors.newSingleThreadExecutor()
    val waiter = pool.submit<FrameHub.Frame?> { hub.awaitFrame(afterSequence = 1, timeoutMs = 2_000) }
    Thread.sleep(80)
    hub.publish(byteArrayOf(2, 3))
    val frame = waiter.get(2, TimeUnit.SECONDS)
    assertNotNull(frame)
    assertEquals(2L, frame!!.sequence)
    assertArrayEquals(byteArrayOf(2, 3), frame.jpeg)
    pool.shutdownNow()
  }

  @Test
  fun `retorna imediatamente se ja existe quadro novo`() {
    val hub = FrameHub()
    hub.publish(byteArrayOf(9))
    val frame = hub.awaitFrame(afterSequence = 0, timeoutMs = 50)
    assertEquals(1L, frame!!.sequence)
  }

  @Test
  fun `retorna nulo no timeout e ao fechar`() {
    val hub = FrameHub()
    assertNull(hub.awaitFrame(0, 50))
    hub.publish(byteArrayOf(1))
    val pool = Executors.newSingleThreadExecutor()
    val waiter = pool.submit<FrameHub.Frame?> { hub.awaitFrame(1, 5_000) }
    Thread.sleep(80)
    hub.close()
    assertNull(waiter.get(2, TimeUnit.SECONDS))
    hub.publish(byteArrayOf(2))
    assertEquals(1L, hub.latest()!!.sequence)
    pool.shutdownNow()
  }
}
