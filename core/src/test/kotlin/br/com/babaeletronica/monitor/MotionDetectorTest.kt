package br.com.babaeletronica.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionDetectorTest {
  private fun grid(changedCells: Int, delta: Float = 30f, base: Float = 50f): FloatArray =
    FloatArray(100) { i -> if (i < changedCells) base + delta else base }

  @Test
  fun `mapeia sensibilidade para fracao de celulas alteradas`() {
    assertEquals(0.60, MotionDetector.thresholdFraction(0), 0.0001)
    assertEquals(0.31, MotionDetector.thresholdFraction(50), 0.0001)
    assertEquals(0.02, MotionDetector.thresholdFraction(100), 0.0001)
    assertEquals(0.60, MotionDetector.thresholdFraction(-5), 0.0001)
    assertEquals(0.02, MotionDetector.thresholdFraction(150), 0.0001)
  }

  @Test
  fun `primeiro quadro e apenas referencia`() {
    val detector = MotionDetector(sensitivity = 50)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(grid(0), 100))
  }

  @Test
  fun `dispara apos dois quadros com movimento suficiente`() {
    val detector = MotionDetector(sensitivity = 50, triggerFrames = 2, releaseMs = 2_000)
    val a = grid(40, delta = 30f)
    val b = grid(40, delta = -30f)
    val c = grid(55, delta = 30f)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(a, 1_000))
    assertEquals(DetectorSignal.Started(atMs = 1_000, peak = 40.0), detector.onGrid(b, 1_100))
    assertNull(detector.onGrid(c, 1_200))
    assertNull(detector.onGrid(c, 1_300))
    assertNull(detector.onGrid(c, 3_299))
    assertEquals(DetectorSignal.Ended(atMs = 1_300, peak = 55.0), detector.onGrid(c, 3_300))
  }

  @Test
  fun `movimento isolado nao dispara`() {
    val detector = MotionDetector(sensitivity = 50)
    val a = grid(45, delta = 30f)
    val b = grid(45, delta = -30f)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(a, 100))
    assertNull(detector.onGrid(a, 200))
    assertNull(detector.onGrid(b, 300))
    assertNull(detector.onGrid(b, 400))
  }

  @Test
  fun `sensibilidade alta detecta menos celulas alteradas`() {
    val detector = MotionDetector(sensitivity = 95)
    val a = grid(8, delta = 30f)
    val b = grid(8, delta = -30f)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(a, 100))
    assertEquals(DetectorSignal.Started(atMs = 100, peak = 8.0), detector.onGrid(b, 200))
  }

  @Test
  fun `sensibilidade baixa exige mais celulas alteradas`() {
    val detector = MotionDetector(sensitivity = 5)
    val a = grid(60, delta = 30f)
    val b = grid(60, delta = -30f)
    assertNull(detector.onGrid(grid(50), 0))
    assertNull(detector.onGrid(grid(0), 100))
    assertNull(detector.onGrid(grid(0), 200))
    assertNull(detector.onGrid(a, 300))
    assertEquals(DetectorSignal.Started(atMs = 300, peak = 60.0), detector.onGrid(b, 400))
  }

  @Test
  fun `reset descarta movimento pendente e finaliza evento ativo`() {
    val detector = MotionDetector(sensitivity = 50, triggerFrames = 2, releaseMs = 1_000)
    val a = grid(40, delta = 30f)
    val b = grid(40, delta = -30f)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(a, 100))
    assertNull(detector.reset(150))
    assertNull(detector.onGrid(b, 200))
    assertNull(detector.onGrid(a, 300))
    assertNull(detector.reset(500))
  }

  @Test
  fun `reset finaliza evento ativo com pico`() {
    val detector = MotionDetector(sensitivity = 50, triggerFrames = 2, releaseMs = 1_000)
    val a = grid(40, delta = 30f)
    val b = grid(40, delta = -30f)
    assertNull(detector.onGrid(grid(0), 0))
    assertNull(detector.onGrid(a, 100))
    assertEquals(DetectorSignal.Started(atMs = 100, peak = 40.0), detector.onGrid(b, 200))
    assertNull(detector.onGrid(a, 300))
    assertEquals(DetectorSignal.Ended(atMs = 500, peak = 40.0), detector.reset(500))
    assertNull(detector.reset(600))
  }

  @Test
  fun `updateSensitivity muda o limiar do detector em uso`() {
    val detector = MotionDetector(sensitivity = 0)
    val a = grid(8, delta = 30f)
    val b = grid(8, delta = -30f)
    assertNull(detector.onGrid(grid(0), 0))
    detector.updateSensitivity(95)
    assertNull(detector.onGrid(a, 100))
    assertEquals(DetectorSignal.Started(atMs = 100, peak = 8.0), detector.onGrid(b, 200))
  }

  @Test(expected = IllegalArgumentException::class)
  fun `recusa grade vazia`() {
    MotionDetector(sensitivity = 50).onGrid(FloatArray(0), 0)
  }
}
