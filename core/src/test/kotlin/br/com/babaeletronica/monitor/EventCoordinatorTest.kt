package br.com.babaeletronica.monitor

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class EventCoordinatorTest {
  private lateinit var dir: Path
  private lateinit var store: MonitorStore
  private lateinit var snapshots: FileSnapshotStore
  private var now = 0L
  private var frame: ByteArray? = byteArrayOf(1, 2, 3)
  private var snapCounter = 0
  private val baseSettings = MonitorSettings(soundSensitivity = 50, motionSensitivity = 50)
  private lateinit var coordinator: EventCoordinator

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("baba-coord-test")
    store = MonitorStore(CliSqliteDatabase(dir.resolve("monitor.db")))
    snapshots = FileSnapshotStore(dir.resolve("snapshots").toFile()) { "s${++snapCounter}" }
    coordinator = EventCoordinator(store, snapshots, baseSettings, clock = { now }, latestFrame = { frame })
  }

  @After
  fun tearDown() {
    runCatching { coordinator.close() }
    Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
  }

  private fun grid(changedCells: Int, delta: Float = 30f): FloatArray =
    FloatArray(100) { i -> if (i < changedCells) 50f + delta else 50f }

  private fun startAndEndSound(startAt: Long, endAt: Long) {
    now = startAt
    coordinator.onSoundLevel(-10.0)
    now = startAt + 300
    coordinator.onSoundLevel(-10.0)
    now = endAt
    coordinator.onSoundLevel(-60.0)
    now = endAt + 1_500
    coordinator.onSoundLevel(-60.0)
  }

  @Test
  fun `registra evento de som com snapshot e finaliza com pico`() {
    now = 1_000
    coordinator.onSoundLevel(-10.0)
    now = 1_300
    coordinator.onSoundLevel(-10.0)

    val active = store.listEvents(10)
    assertEquals(1, active.size)
    val event = active.first()
    assertEquals(EventType.SOUND, event.type)
    assertEquals(1_000L, event.startedAt)
    assertNull(event.endedAt)
    assertEquals(-10.0, event.peak, 0.001)
    assertEquals("sound_1000_s1.jpg", event.snapshot)
    assertNotNull(snapshots.read("sound_1000_s1.jpg"))
    assertEquals(1, coordinator.activeEvents().size)
    assertEquals(event.id, coordinator.activeEvents().first().id)

    now = 1_400
    coordinator.onSoundLevel(-4.0)
    now = 2_000
    coordinator.onSoundLevel(-60.0)
    now = 3_499
    coordinator.onSoundLevel(-60.0)
    assertTrue(coordinator.activeEvents().isNotEmpty())
    now = 3_500
    coordinator.onSoundLevel(-60.0)

    val done = store.getEvent(event.id)!!
    assertEquals(2_000L, done.endedAt)
    assertEquals(1_000L, done.durationMs)
    assertEquals(-4.0, done.peak, 0.001)
    assertTrue(coordinator.activeEvents().isEmpty())
  }

  @Test
  fun `ignora som quando deteccao esta desligada`() {
    coordinator.applySettings(baseSettings.copy(soundDetection = false))
    now = 1_000
    coordinator.onSoundLevel(-1.0)
    now = 2_000
    coordinator.onSoundLevel(-1.0)
    assertTrue(store.listEvents(10).isEmpty())
  }

  @Test
  fun `desligar deteccao finaliza evento ativo`() {
    now = 1_000
    coordinator.onSoundLevel(-10.0)
    now = 1_300
    coordinator.onSoundLevel(-10.0)
    now = 1_500
    coordinator.applySettings(baseSettings.copy(soundDetection = false))

    val event = store.listEvents(10).single()
    assertEquals(1_500L, event.endedAt)
    assertTrue(coordinator.activeEvents().isEmpty())
    now = 2_000
    coordinator.onSoundLevel(-1.0)
    now = 3_000
    coordinator.onSoundLevel(-1.0)
    assertEquals(1, store.listEvents(10).size)
  }

  @Test
  fun `detecta movimento e encerra apos silencio`() {
    val a = grid(40, 30f)
    val b = grid(40, -30f)
    coordinator.onMotionGrid(grid(0))
    now = 100
    coordinator.onMotionGrid(a)
    now = 200
    coordinator.onMotionGrid(b)

    val event = store.listEvents(10).single()
    assertEquals(EventType.MOTION, event.type)
    assertEquals(100L, event.startedAt)
    assertEquals(40.0, event.peak, 0.001)
    assertEquals("motion_100_s1.jpg", event.snapshot)
    assertEquals(1, coordinator.activeEvents().size)

    now = 300
    coordinator.onMotionGrid(b)
    now = 2_299
    coordinator.onMotionGrid(b)
    assertTrue(coordinator.activeEvents().isNotEmpty())
    now = 2_300
    coordinator.onMotionGrid(b)
    val done = store.getEvent(event.id)!!
    assertEquals(300L, done.endedAt)
    assertEquals(200L, done.durationMs)
    assertTrue(coordinator.activeEvents().isEmpty())
  }

  @Test
  fun `resetMotion finaliza evento ativo no instante atual`() {
    val a = grid(40, 30f)
    val b = grid(40, -30f)
    coordinator.onMotionGrid(grid(0))
    now = 100
    coordinator.onMotionGrid(a)
    now = 200
    coordinator.onMotionGrid(b)
    now = 450
    coordinator.resetMotion()

    val event = store.listEvents(10).single()
    assertEquals(450L, event.endedAt)
    assertEquals(40.0, event.peak, 0.001)
    assertTrue(coordinator.activeEvents().isEmpty())

    now = 500
    coordinator.onMotionGrid(grid(0))
    now = 600
    coordinator.onMotionGrid(a)
    now = 700
    coordinator.onMotionGrid(b)
    assertEquals(2, store.listEvents(10).size)
  }

  @Test
  fun `aplica novas sensibilidades imediatamente`() {
    coordinator.applySettings(baseSettings.copy(soundSensitivity = 0, motionSensitivity = 0))
    now = 0
    coordinator.onSoundLevel(-20.0)
    now = 500
    coordinator.onSoundLevel(-20.0)
    assertTrue(store.listEvents(10).isEmpty())

    now = 600
    coordinator.applySettings(MonitorSettings(soundSensitivity = 200, motionSensitivity = -10))
    assertEquals(100, coordinator.settings.soundSensitivity)
    assertEquals(0, coordinator.settings.motionSensitivity)

    now = 700
    coordinator.onSoundLevel(-20.0)
    now = 1_000
    coordinator.onSoundLevel(-20.0)
    val event = store.listEvents(10).single()
    assertEquals(700L, event.startedAt)
  }

  @Test
  fun `poda eventos antigos e apaga snapshots orfaos`() {
    val limited = EventCoordinator(store, snapshots, baseSettings, clock = { now }, latestFrame = { frame }, maxEvents = 2)
    coordinator = limited
    startAndEndSound(1_000, 2_000)
    startAndEndSound(5_000, 6_000)
    now = 9_000
    limited.onSoundLevel(-10.0)
    now = 9_300
    limited.onSoundLevel(-10.0)

    assertNull(snapshots.read("sound_1000_s1.jpg"))
    assertNotNull(snapshots.read("sound_5000_s2.jpg"))
    assertNotNull(snapshots.read("sound_9000_s3.jpg"))
    val events = store.listEvents(10)
    assertEquals(2, events.size)
    assertEquals(listOf(9_000L, 5_000L), events.map { it.startedAt })
  }

  @Test
  fun `close finaliza eventos ativos`() {
    now = 1_000
    coordinator.onSoundLevel(-10.0)
    now = 1_300
    coordinator.onSoundLevel(-10.0)
    now = 2_000
    coordinator.close()
    assertEquals(2_000L, store.listEvents(10).single().endedAt)
    assertTrue(coordinator.activeEvents().isEmpty())
  }

  @Test
  fun `registra evento mesmo sem snapshot disponivel`() {
    val withoutFrame = EventCoordinator(
      store = store,
      snapshots = snapshots,
      initialSettings = baseSettings,
      clock = { now },
      latestFrame = { throw IllegalStateException("câmera sem quadro") },
    )
    coordinator = withoutFrame
    now = 1_000
    withoutFrame.onSoundLevel(-10.0)
    now = 1_300
    withoutFrame.onSoundLevel(-10.0)
    val event = store.listEvents(10).single()
    assertNull(event.snapshot)
    assertEquals(EventType.SOUND, event.type)
  }
}
