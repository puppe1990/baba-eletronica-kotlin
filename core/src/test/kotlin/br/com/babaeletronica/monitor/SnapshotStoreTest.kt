package br.com.babaeletronica.monitor

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SnapshotStoreTest {
  private lateinit var dir: File
  private lateinit var store: FileSnapshotStore

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("baba-snap-test").toFile()
    store = FileSnapshotStore(File(dir, "snapshots")) { "abc123" }
  }

  @After
  fun tearDown() {
    dir.deleteRecursively()
  }

  @Test
  fun `salva snapshot com nome previsivel e le de volta`() {
    val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
    val name = store.save(EventType.SOUND, 1_700L, jpeg)
    assertEquals("sound_1700_abc123.jpg", name)
    assertArrayEquals(jpeg, store.read(name))
    assertTrue(File(File(dir, "snapshots"), name).isFile)
  }

  @Test
  fun `apaga snapshot existente sem falhar em ausente`() {
    val name = store.save(EventType.MOTION, 10L, byteArrayOf(1))
    store.delete(name)
    assertNull(store.read(name))
    store.delete(name)
    store.delete("nao_existe.jpg")
  }

  @Test
  fun `impede travessia de diretorio`() {
    File(dir, "segredo.txt").writeText("segredo")
    assertNull(store.read("../segredo.txt"))
    assertNull(store.read("/etc/passwd"))
    store.delete("../segredo.txt")
    assertTrue(File(dir, "segredo.txt").exists())
  }

  @Test
  fun `sanitiza identificador gerado`() {
    val weird = FileSnapshotStore(File(dir, "snapshots2")) { "../x y" }
    val name = weird.save(EventType.SOUND, 55L, byteArrayOf(9))
    assertTrue(name.matches(Regex("sound_55_[a-zA-Z0-9]+\\.jpg")))
    assertTrue(name.startsWith("sound_55_xy.jpg"))
    assertFalse(name.contains(".."))
    assertFalse(name.contains("/"))
  }

  @Test
  fun `tipos de conteudo por extensao`() {
    assertEquals("text/html; charset=utf-8", ContentTypes.forPath("index.html"))
    assertEquals("text/css; charset=utf-8", ContentTypes.forPath("app.css"))
    assertEquals("text/javascript; charset=utf-8", ContentTypes.forPath("app.js"))
    assertEquals("application/manifest+json", ContentTypes.forPath("manifest.webmanifest"))
    assertEquals("image/png", ContentTypes.forPath("icons/icon-192.png"))
    assertEquals("image/jpeg", ContentTypes.forPath("foto.jpg"))
    assertEquals("application/octet-stream", ContentTypes.forPath("arquivo.bin"))
  }

  @Test
  fun `mapa de assets resolve caminhos e ignora barra inicial`() {
    val assets = MapWebAssets(mapOf("index.html" to "<h1>Oi</h1>", "app.js" to "console.log(1)"))
    assertEquals("<h1>Oi</h1>", assets.get("index.html")?.bytes?.toString(Charsets.UTF_8))
    assertEquals("<h1>Oi</h1>", assets.get("/index.html")?.bytes?.toString(Charsets.UTF_8))
    assertEquals("text/javascript; charset=utf-8", assets.get("app.js")?.contentType)
    assertNull(assets.get("nao-existe.js"))
  }
}
