package br.com.babaeletronica.monitor

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MonitorStoreTest {
  private lateinit var dir: Path
  private lateinit var db: CliSqliteDatabase
  private lateinit var store: MonitorStore

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("baba-store-test")
    db = CliSqliteDatabase(dir.resolve("monitor.db"))
    store = MonitorStore(db)
  }

  @After
  fun tearDown() {
    Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
  }

  @Test
  fun `comeca com configuracoes padrao seguras`() {
    val settings = store.loadSettings()
    assertEquals(MonitorSettings(), settings)
    assertTrue(settings.soundDetection)
    assertTrue(settings.motionDetection)
    assertEquals(35, settings.soundSensitivity)
    assertEquals(50, settings.motionSensitivity)
    assertTrue(settings.soundAlert)
    assertFalse(settings.motionAlert)
  }

  @Test
  fun `gravacao de ajustes evita upsert ausente no sqlite do android 10`() {
    assertFalse(MonitorStore.SETTING_WRITE_SQL.contains("ON CONFLICT", ignoreCase = true))
    assertTrue(MonitorStore.SETTING_WRITE_SQL.contains("INSERT OR REPLACE", ignoreCase = true))
  }

  @Test
  fun `salva e recarrega configuracoes`() {
    val changed = MonitorSettings(
      soundDetection = false,
      motionDetection = true,
      soundSensitivity = 80,
      motionSensitivity = 10,
      soundAlert = false,
      motionAlert = true,
    )
    store.saveSettings(changed)
    assertEquals(changed, MonitorStore(CliSqliteDatabase(dir.resolve("monitor.db"))).loadSettings())
  }

  @Test
  fun `limita sensibilidades ao intervalo valido`() {
    store.saveSettings(MonitorSettings(soundSensitivity = 999, motionSensitivity = -20))
    assertEquals(100, store.loadSettings().soundSensitivity)
    assertEquals(0, store.loadSettings().motionSensitivity)
    val normalized = MonitorSettings(soundSensitivity = 999, motionSensitivity = -20).validated()
    assertEquals(100, normalized.soundSensitivity)
    assertEquals(0, normalized.motionSensitivity)
  }

  @Test
  fun `ignora valores invalidos gravados no banco`() {
    db.exec("INSERT INTO settings(key, value) VALUES(?, ?)", listOf("sound_detection", "talvez"))
    db.exec("INSERT INTO settings(key, value) VALUES(?, ?)", listOf("motion_sensitivity", "abc"))
    db.exec("INSERT INTO settings(key, value) VALUES(?, ?)", listOf("sound_alert", "false"))
    val loaded = store.loadSettings()
    assertTrue(loaded.soundDetection)
    assertEquals(50, loaded.motionSensitivity)
    assertFalse(loaded.soundAlert)
  }

  @Test
  fun `gera pin na primeira vez e reutiliza depois`() {
    var calls = 0
    val pin = store.ensurePin { calls++; "4821" }
    assertEquals("4821", pin)
    assertEquals("4821", store.ensurePin { calls++; "9999" })
    assertEquals(1, calls)
    assertEquals("4821", store.getPin())
  }

  @Test
  fun `substitui pin existente invalido`() {
    db.exec("INSERT INTO settings(key, value) VALUES('pin', 'abc')")
    assertEquals("1234", store.ensurePin { "1234" })
  }

  @Test(expected = IllegalArgumentException::class)
  fun `recusa pin fora do formato`() {
    store.setPin("12a4")
  }

  @Test
  fun `inicia evento ativo e finaliza com pico e duracao`() {
    val id = store.startEvent(EventType.SOUND, startedAt = 1_000L, peak = -30.0, snapshot = "s1.jpg")
    val active = store.getEvent(id)
    assertNotNull(active)
    assertEquals(EventType.SOUND, active!!.type)
    assertEquals(1_000L, active.startedAt)
    assertEquals(-30.0, active.peak, 0.001)
    assertNull(active.endedAt)
    assertNull(active.durationMs)
    assertEquals("s1.jpg", active.snapshot)

    store.finishEvent(id, endedAt = 2_500L, peak = -12.5)
    val done = store.getEvent(id)!!
    assertEquals(2_500L, done.endedAt)
    assertEquals(1_500L, done.durationMs)
    assertEquals(-12.5, done.peak, 0.001)
  }

  @Test
  fun `lista eventos mais recentes primeiro com paginacao`() {
    val a = store.startEvent(EventType.SOUND, 100L, -20.0, null)
    store.finishEvent(a, 200L, -18.0)
    val b = store.startEvent(EventType.MOTION, 300L, 12.0, "m1.jpg")
    store.finishEvent(b, 500L, 15.0)
    val c = store.startEvent(EventType.SOUND, 600L, -10.0, "s2.jpg")

    val first = store.listEvents(limit = 2)
    assertEquals(listOf(c, b), first.map { it.id })
    assertEquals(EventType.SOUND, first[0].type)
    assertNull(first[0].endedAt)
    assertEquals("m1.jpg", first[1].snapshot)

    val second = store.listEvents(limit = 2, beforeId = b)
    assertEquals(listOf(a), second.map { it.id })
  }

  @Test
  fun `limita o tamanho da pagina`() {
    repeat(5) { store.startEvent(EventType.SOUND, 100L + it, -20.0, null) }
    assertEquals(3, store.listEvents(limit = 3).size)
    assertEquals(5, store.listEvents(limit = 99_999).size)
    assertEquals(0, store.listEvents(limit = 0).size)
  }

  @Test
  fun `apaga evento individual e informa snapshot`() {
    val id = store.startEvent(EventType.MOTION, 10L, 8.0, "foto.jpg")
    assertEquals("foto.jpg", store.getEvent(id)?.snapshot)
    assertTrue(store.deleteEvent(id))
    assertNull(store.getEvent(id))
    assertFalse(store.deleteEvent(id))
  }

  @Test
  fun `poda eventos antigos e devolve snapshots removidos`() {
    val ids = (1..6).map { n -> store.startEvent(EventType.SOUND, n * 100L, -20.0, if (n % 2 == 0) "snap$n.jpg" else null) }
    val removed = store.pruneEvents(keep = 3)
    assertEquals(setOf("snap2.jpg"), removed.toSet())
    assertEquals(3, store.listEvents(100).size)
    assertEquals(listOf(ids[5], ids[4], ids[3]), store.listEvents(100).map { it.id })
    assertTrue(store.pruneEvents(keep = 3).isEmpty())
  }

  @Test
  fun `limpa todos os eventos e devolve snapshots`() {
    store.startEvent(EventType.SOUND, 1L, -20.0, "a.jpg")
    store.startEvent(EventType.MOTION, 2L, 5.0, null)
    store.startEvent(EventType.SOUND, 3L, -20.0, "b.jpg")
    assertEquals(setOf("a.jpg", "b.jpg"), store.deleteAllEvents().toSet())
    assertTrue(store.listEvents(10).isEmpty())
  }

  @Test
  fun `escapa aspas em valores de texto`() {
    val id = store.startEvent(EventType.SOUND, 1L, -1.0, "foto'com'aspas.jpg")
    assertEquals("foto'com'aspas.jpg", store.getEvent(id)?.snapshot)
    store.setPin("4321")
    assertEquals("4321", store.getPin())
  }
}
