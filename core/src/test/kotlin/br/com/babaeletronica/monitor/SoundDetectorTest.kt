package br.com.babaeletronica.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SoundDetectorTest {
  @Test
  fun `silencio fica no piso de -90 dBFS`() {
    assertEquals(-90.0, SoundLevel.dbFromPcm16(ShortArray(640)), 0.001)
  }

  @Test
  fun `onda quadrada de amplitude maxima fica perto de 0 dBFS`() {
    val samples = ShortArray(640) { i -> if (i % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
    assertEquals(0.0, SoundLevel.dbFromPcm16(samples), 0.1)
  }

  @Test
  fun `senoide de meia escala fica perto de -9 dBFS`() {
    val samples = ShortArray(640) { i -> (16384 * sin(2 * PI * 440 * i / 16000.0)).toInt().toShort() }
    assertEquals(-9.03, SoundLevel.dbFromPcm16(samples), 0.3)
  }

  @Test
  fun `converte nivel em porcentagem e sensibilidade em limiar`() {
    assertEquals(0.0, SoundLevel.levelPercent(-60.0), 0.001)
    assertEquals(100.0, SoundLevel.levelPercent(0.0), 0.001)
    assertEquals(50.0, SoundLevel.levelPercent(-30.0), 0.001)
    assertEquals(0.0, SoundLevel.levelPercent(-90.0), 0.001)
    assertEquals(-12.0, SoundLevel.thresholdDbForSensitivity(0), 0.001)
    assertEquals(-30.0, SoundLevel.thresholdDbForSensitivity(50), 0.001)
    assertEquals(-48.0, SoundLevel.thresholdDbForSensitivity(100), 0.001)
    assertEquals(-48.0, SoundLevel.thresholdDbForSensitivity(300), 0.001)
  }

  @Test
  fun `barulho curto nao dispara evento`() {
    val detector = SoundDetector(thresholdDb = -30.0)
    assertNull(detector.onSample(-20.0, 0))
    assertNull(detector.onSample(-20.0, 150))
    assertNull(detector.onSample(-50.0, 250))
    assertNull(detector.onSample(-20.0, 300))
    assertNull(detector.onSample(-50.0, 700))
  }

  @Test
  fun `dispara depois de sustentar o barulho pelo tempo minimo`() {
    val detector = SoundDetector(thresholdDb = -30.0, triggerMs = 300, releaseMs = 1500)
    assertNull(detector.onSample(-20.0, 0))
    assertNull(detector.onSample(-18.0, 150))
    assertEquals(DetectorSignal.Started(atMs = 0, peak = -15.0), detector.onSample(-15.0, 300))
    assertNull(detector.onSample(-10.0, 400))
    assertNull(detector.onSample(-40.0, 500))
    assertNull(detector.onSample(-40.0, 1_999))
    assertEquals(DetectorSignal.Ended(atMs = 500, peak = -10.0), detector.onSample(-40.0, 2_000))
  }

  @Test
  fun `histerese mantem evento ativo um pouco abaixo do limiar`() {
    val detector = SoundDetector(thresholdDb = -30.0, triggerMs = 100, releaseMs = 500, hysteresisDb = 3.0)
    assertNull(detector.onSample(-20.0, 0))
    assertEquals(DetectorSignal.Started(0, -20.0), detector.onSample(-20.0, 100))
    assertNull(detector.onSample(-32.0, 700))
    assertNull(detector.onSample(-32.0, 1_500))
    assertNull(detector.onSample(-40.0, 1_600))
    assertEquals(DetectorSignal.Ended(1_600, -20.0), detector.onSample(-40.0, 2_100))
  }

  @Test
  fun `reset finaliza evento ativo e limpa o estado`() {
    val detector = SoundDetector(thresholdDb = -30.0, triggerMs = 100, releaseMs = 500)
    assertNull(detector.onSample(-20.0, 0))
    assertEquals(DetectorSignal.Started(0, -20.0), detector.onSample(-20.0, 100))
    assertNull(detector.onSample(-10.0, 150))
    assertEquals(DetectorSignal.Ended(atMs = 900, peak = -10.0), detector.reset(900))
    assertNull(detector.reset(1_000))
    assertNull(detector.onSample(-40.0, 1_100))
  }

  @Test
  fun `novo limiar vale para o proximo ciclo`() {
    val detector = SoundDetector(thresholdDb = -30.0, triggerMs = 100, releaseMs = 500)
    detector.updateThreshold(-10.0)
    assertNull(detector.onSample(-20.0, 0))
    assertNull(detector.onSample(-20.0, 500))
    assertNull(detector.onSample(-10.0, 600))
    assertEquals(DetectorSignal.Started(600, -10.0), detector.onSample(-10.0, 700))
    assertTrue(detector.isActive)
  }

  @Test
  fun `comeca inativo`() {
    assertNull(SoundDetector(thresholdDb = -30.0).onSample(-60.0, 0))
  }
}
