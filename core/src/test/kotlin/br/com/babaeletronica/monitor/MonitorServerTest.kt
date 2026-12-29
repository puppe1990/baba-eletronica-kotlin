package br.com.babaeletronica.monitor

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class MonitorServerTest {
  private lateinit var dir: Path
  private lateinit var store: MonitorStore
  private lateinit var snapshots: FileSnapshotStore
  private lateinit var frames: FrameHub
  private lateinit var audio: AudioBuffer
  private lateinit var auth: AuthManager
  private lateinit var controller: FakeController
  private lateinit var coordinator: EventCoordinator
  private lateinit var api: MonitorApi
  private lateinit var server: MonitorServer
  private val http: HttpClient = HttpClient.newBuilder()
    .version(HttpClient.Version.HTTP_1_1)
    .connectTimeout(Duration.ofSeconds(3))
    .build()
  private var now = 10_000L
  private var ids = 0

  private class FakeController : MonitorController {
    var status = RuntimeStatus(
      monitoring = true,
      cameraFacing = "back",
      torch = false,
      soundLevelDb = -42.34,
      batteryPercent = 87,
      charging = true,
      deviceName = "Galaxy S9+",
      version = "1.0.0",
    )
    var torchCalls = 0
    var cameraCalls = 0

    override fun runtimeStatus(): RuntimeStatus = status

    override fun setTorch(on: Boolean): Boolean {
      torchCalls++
      status = status.copy(torch = on)
      return status.torch
    }

    override fun setCamera(facing: String): String {
      cameraCalls++
      status = status.copy(cameraFacing = facing, torch = false)
      return status.cameraFacing
    }
  }

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("baba-server-test")
    now = 10_000L
    store = MonitorStore(CliSqliteDatabase(dir.resolve("monitor.db")))
    store.setPin("1234")
    snapshots = FileSnapshotStore(dir.resolve("snapshots").toFile()) { "s${++ids}" }
    frames = FrameHub()
    audio = AudioBuffer(capacityBytes = 4096)
    auth = AuthManager(pinProvider = { store.getPin() }, sessionTtlMs = 3_600_000, clock = { now })
    controller = FakeController()
    coordinator = EventCoordinator(
      store = store,
      snapshots = snapshots,
      initialSettings = store.loadSettings(),
      clock = { now },
      latestFrame = { frames.latest()?.jpeg },
    )
    val assets = MapWebAssets(
      mapOf(
        "index.html" to "<!doctype html><html><head><title>Babá Eletrônica</title><link rel=\"stylesheet\" href=\"/app.css\"></head><body><div id=\"app\">Oi</div><script src=\"/app.js\"></script></body></html>",
        "app.css" to "body{background:#0b1020;color:#fff}",
        "app.js" to "console.log('baba');",
        "manifest.webmanifest" to "{}",
        "icons/icon-192.png" to "PNG",
      ),
    )
    api = MonitorApi(
      store = store,
      snapshots = snapshots,
      assets = assets,
      coordinator = coordinator,
      controller = controller,
      frames = frames,
      auth = auth,
      clock = { now },
      startedAtMs = 5_000L,
      throttle = LoginThrottle(maxAttempts = 5, windowMs = 30_000),
      version = "1.0.0",
    )
    server = MonitorServer(port = 0, api = api, frames = frames, audio = audio, bindAddress = "127.0.0.1")
    server.start()
  }

  @After
  fun tearDown() {
    server.stop()
    Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
  }

  private data class Res(val status: Int, val headers: java.net.http.HttpHeaders, val body: ByteArray) {
    val text: String get() = body.toString(Charsets.UTF_8)
    fun json(): JSONObject = JSONObject(text)
    fun setCookie(): String = headers.allValues("Set-Cookie").first()
  }

  private fun call(method: String, path: String, body: String? = null, cookie: String? = null): Res {
    val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}$path"))
      .timeout(Duration.ofSeconds(5))
    if (cookie != null) builder.header("Cookie", cookie)
    if (body != null) {
      builder.header("Content-Type", "application/json")
      builder.method(method, HttpRequest.BodyPublishers.ofString(body))
    } else {
      builder.method(method, HttpRequest.BodyPublishers.noBody())
    }
    val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    return Res(response.statusCode(), response.headers(), response.body())
  }

  private fun login(pin: String = "1234"): String {
    val res = call("POST", "/api/login", """{"pin":"$pin"}""")
    assertEquals(200, res.status)
    return res.setCookie().substringBefore(";")
  }

  private fun openSocket(): Socket = Socket("127.0.0.1", server.port).apply { soTimeout = 3_000 }

  private fun readAll(socket: Socket): ByteArray {
    val out = ByteArrayOutputStream()
    val input = socket.getInputStream()
    val buffer = ByteArray(4096)
    try {
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
      }
    } catch (_: SocketTimeoutException) {
      // alguns handlers mantêm a conexão aberta; o que importa é o que já chegou
    }
    return out.toByteArray()
  }

  private fun readUntil(socket: Socket, marker: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    val input = socket.getInputStream()
    val buffer = ByteArray(4096)
    while (indexOf(out.toByteArray(), marker) < 0) {
      val n = input.read(buffer)
      if (n < 0) break
      out.write(buffer, 0, n)
    }
    return out.toByteArray()
  }

  private fun readHttpHead(input: InputStream): String {
    val out = ByteArrayOutputStream()
    while (true) {
      val b = input.read()
      if (b < 0) break
      out.write(b)
      val bytes = out.toByteArray()
      if (bytes.size >= 4 && bytes[bytes.size - 4] == '\r'.code.toByte() && bytes[bytes.size - 3] == '\n'.code.toByte() &&
        bytes[bytes.size - 2] == '\r'.code.toByte() && bytes[bytes.size - 1] == '\n'.code.toByte()
      ) {
        break
      }
    }
    return out.toString(Charsets.ISO_8859_1)
  }

  private fun readFully(input: InputStream, count: Int): ByteArray {
    val data = ByteArray(count)
    var read = 0
    while (read < count) {
      val n = input.read(data, read, count - read)
      if (n < 0) break
      read += n
    }
    assertEquals(count, read)
    return data
  }

  private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
    if (needle.isEmpty()) return 0
    outer@ for (i in 0..haystack.size - needle.size) {
      for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
      return i
    }
    return -1
  }

  @Test
  fun `health e index respondem sem autenticacao com cabecalhos de seguranca`() {
    val health = call("GET", "/healthz")
    assertEquals(200, health.status)
    assertEquals(true, health.json().getBoolean("ok"))
    assertEquals("baba-eletronica", health.json().getString("app"))
    assertEquals("1.0.0", health.json().getString("version"))

    val index = call("GET", "/")
    assertEquals(200, index.status)
    assertTrue(index.text.contains("<title>Babá Eletrônica</title>"))
    assertEquals("text/html; charset=utf-8", index.headers.firstValue("Content-Type").get())
    assertEquals("no-cache", index.headers.firstValue("Cache-Control").get())
    assertEquals("nosniff", index.headers.firstValue("X-Content-Type-Options").get())
    assertEquals("DENY", index.headers.firstValue("X-Frame-Options").get())
    assertTrue(index.headers.firstValue("Content-Security-Policy").get().contains("default-src 'self'"))
    assertEquals("no-referrer", index.headers.firstValue("Referrer-Policy").get())

    val css = call("GET", "/app.css")
    assertEquals(200, css.status)
    assertTrue(css.headers.firstValue("Content-Type").get().startsWith("text/css"))

    val icon = call("GET", "/icons/icon-192.png")
    assertEquals(200, icon.status)
    assertEquals("image/png", icon.headers.firstValue("Content-Type").get())
    assertEquals("public, max-age=86400", icon.headers.firstValue("Cache-Control").get())

    val missing = call("GET", "/nao-existe")
    assertEquals(404, missing.status)
    assertTrue(missing.json().has("error"))
  }

  @Test
  fun `rota de api exige sessao e login com pin cria cookie`() {
    val unauth = call("GET", "/api/status")
    assertEquals(401, unauth.status)
    assertTrue(unauth.json().getString("error").contains("PIN"))

    assertEquals(401, call("POST", "/api/login", """{"pin":"0000"}""").status)
    assertEquals(400, call("POST", "/api/login", "não é json").status)
    assertEquals(400, call("POST", "/api/login", """{"pin":1234}""").status)

    val login = call("POST", "/api/login", """{"pin":"1234"}""")
    assertEquals(200, login.status)
    assertEquals(true, login.json().getBoolean("ok"))
    val setCookie = login.setCookie()
    assertTrue(setCookie.startsWith("baba_session="))
    assertTrue(setCookie.contains("HttpOnly"))
    assertTrue(setCookie.contains("SameSite=Lax"))
    assertTrue(setCookie.contains("Path=/"))
    assertTrue(setCookie.contains("Max-Age=3600"))
    val cookie = setCookie.substringBefore(";")

    val status = call("GET", "/api/status", cookie = cookie)
    assertEquals(200, status.status)
    val json = status.json()
    assertEquals(true, json.getBoolean("monitoring"))
    assertEquals("back", json.getString("camera"))
    assertEquals(false, json.getBoolean("torch"))
    assertEquals(true, json.getBoolean("cameraReady"))
    assertEquals(true, json.getBoolean("microphoneReady"))
    assertEquals(87, json.getInt("battery"))
    assertEquals(true, json.getBoolean("charging"))
    assertEquals("Galaxy S9+", json.getString("deviceName"))
    assertEquals("1.0.0", json.getString("version"))
    assertEquals(5, json.getLong("uptimeSec"))
    assertEquals(-42.3, json.getDouble("soundLevelDb"), 0.001)
    assertEquals(29.5, json.getDouble("soundPercent"), 0.001)
    assertEquals(-24.6, json.getDouble("soundThresholdDb"), 0.001)
    assertEquals(59.0, json.getDouble("soundThresholdPercent"), 0.001)
    assertEquals(10_000L, json.getLong("serverTime"))
    assertEquals(35, json.getJSONObject("settings").getInt("soundSensitivity"))
    assertEquals(0, json.getJSONArray("activeEvents").length())
    assertFalse(json.has("pin"))
    assertFalse(json.getJSONObject("settings").has("pin"))

    val logout = call("POST", "/api/logout", cookie = cookie)
    assertEquals(200, logout.status)
    assertTrue(logout.setCookie().contains("Max-Age=0"))
    assertEquals(401, call("GET", "/api/status", cookie = cookie).status)
  }

  @Test
  fun `bloqueia forca bruta apos cinco erros`() {
    repeat(5) { assertEquals(401, call("POST", "/api/login", """{"pin":"0000"}""").status) }
    val blocked = call("POST", "/api/login", """{"pin":"1234"}""")
    assertEquals(429, blocked.status)
    assertEquals("30", blocked.headers.firstValue("Retry-After").get())
    assertTrue(blocked.json().getString("error").contains("Muitas tentativas"))

    now += 30_000
    assertEquals(200, call("POST", "/api/login", """{"pin":"1234"}""").status)
  }

  @Test
  fun `atualiza configuracoes parcialmente e persiste no sqlite`() {
    val cookie = login()
    val res = call(
      "POST",
      "/api/settings",
      """{"soundSensitivity":80,"motionDetection":false,"soundAlert":false}""",
      cookie,
    )
    assertEquals(200, res.status)
    val json = res.json()
    val settings = json.getJSONObject("settings")
    assertEquals(80, settings.getInt("soundSensitivity"))
    assertEquals(50, settings.getInt("motionSensitivity"))
    assertEquals(false, settings.getBoolean("motionDetection"))
    assertEquals(false, settings.getBoolean("soundAlert"))
    assertEquals(true, settings.getBoolean("soundDetection"))
    assertEquals(-40.8, json.getDouble("soundThresholdDb"), 0.001)
    assertEquals(32.0, json.getDouble("soundThresholdPercent"), 0.001)

    val stored = store.loadSettings()
    assertEquals(80, stored.soundSensitivity)
    assertFalse(stored.motionDetection)
    assertFalse(stored.soundAlert)
    assertEquals(stored, coordinator.settings)

    assertEquals(400, call("POST", "/api/settings", """{"soundSensitivity":150}""", cookie).status)
    assertEquals(400, call("POST", "/api/settings", """{"motionSensitivity":"alto"}""", cookie).status)
    assertEquals(400, call("POST", "/api/settings", """{"desconhecida":true}""", cookie).status)
    assertEquals(400, call("POST", "/api/settings", "[]", cookie).status)
    assertEquals(400, call("POST", "/api/settings", "{", cookie).status)
    assertEquals(80, store.loadSettings().soundSensitivity)
    assertEquals(405, call("GET", "/api/settings", cookie = cookie).status)
  }

  @Test
  fun `controla lanterna e camera pelo controlador`() {
    val cookie = login()
    val torch = call("POST", "/api/torch", """{"on":true}""", cookie)
    assertEquals(200, torch.status)
    assertEquals(true, torch.json().getBoolean("torch"))
    assertEquals(1, controller.torchCalls)
    assertEquals(400, call("POST", "/api/torch", """{"on":"sim"}""", cookie).status)
    assertEquals(400, call("POST", "/api/torch", "{}", cookie).status)
    assertEquals(405, call("GET", "/api/torch", cookie = cookie).status)

    val camera = call("POST", "/api/camera", """{"facing":"front"}""", cookie)
    assertEquals(200, camera.status)
    assertEquals("front", camera.json().getString("camera"))
    assertEquals(false, camera.json().getBoolean("torch"))
    assertEquals(1, controller.cameraCalls)
    assertEquals(400, call("POST", "/api/camera", """{"facing":"side"}""", cookie).status)
    assertEquals(400, call("POST", "/api/camera", "{}", cookie).status)
    assertEquals(405, call("GET", "/api/camera", cookie = cookie).status)
  }

  @Test
  fun `lista e pagina eventos com snapshots`() {
    val cookie = login()
    val s1 = snapshots.save(EventType.SOUND, 100, byteArrayOf(1, 2, 3))
    val e1 = store.startEvent(EventType.SOUND, 100, -20.0, s1)
    store.finishEvent(e1, 400, -12.0)
    val e2 = store.startEvent(EventType.MOTION, 500, 30.0, null)
    store.finishEvent(e2, 900, 45.5)
    val s3 = snapshots.save(EventType.SOUND, 1_000, byteArrayOf(4, 5))
    val e3 = store.startEvent(EventType.SOUND, 1_000, -8.0, s3)

    val first = call("GET", "/api/events?limit=2", cookie = cookie)
    assertEquals(200, first.status)
    val firstJson = first.json()
    assertTrue(firstJson.getBoolean("hasMore"))
    val events = firstJson.getJSONArray("events")
    assertEquals(2, events.length())
    val newest = events.getJSONObject(0)
    assertEquals(e3, newest.getLong("id"))
    assertEquals("sound", newest.getString("type"))
    assertEquals(1_000L, newest.getLong("startedAt"))
    assertTrue(newest.isNull("endedAt"))
    assertTrue(newest.isNull("durationMs"))
    assertEquals(-8.0, newest.getDouble("peak"), 0.001)
    assertEquals(true, newest.getBoolean("hasSnapshot"))
    val middle = events.getJSONObject(1)
    assertEquals(e2, middle.getLong("id"))
    assertEquals("motion", middle.getString("type"))
    assertEquals(400L, middle.getLong("durationMs"))
    assertEquals(45.5, middle.getDouble("peak"), 0.001)
    assertEquals(false, middle.getBoolean("hasSnapshot"))
    assertFalse(middle.has("snapshot"))

    val second = call("GET", "/api/events?limit=2&before=$e2", cookie = cookie)
    assertEquals(200, second.status)
    assertFalse(second.json().getBoolean("hasMore"))
    assertEquals(1, second.json().getJSONArray("events").length())
    assertEquals(e1, second.json().getJSONArray("events").getJSONObject(0).getLong("id"))

    val snapshot = call("GET", "/api/events/$e1/snapshot.jpg", cookie = cookie)
    assertEquals(200, snapshot.status)
    assertEquals("image/jpeg", snapshot.headers.firstValue("Content-Type").get())
    assertArrayEquals(byteArrayOf(1, 2, 3), snapshot.body)
    assertEquals(404, call("GET", "/api/events/$e2/snapshot.jpg", cookie = cookie).status)
    assertEquals(404, call("GET", "/api/events/99999/snapshot.jpg", cookie = cookie).status)

    assertEquals(400, call("GET", "/api/events?limit=abc", cookie = cookie).status)
    assertEquals(400, call("GET", "/api/events?limit=0", cookie = cookie).status)
    assertEquals(400, call("GET", "/api/events?limit=201", cookie = cookie).status)
    assertEquals(400, call("GET", "/api/events?before=abc", cookie = cookie).status)
  }

  @Test
  fun `apaga evento e limpa historico removendo arquivos`() {
    val cookie = login()
    val s1 = snapshots.save(EventType.SOUND, 100, byteArrayOf(1))
    val e1 = store.startEvent(EventType.SOUND, 100, -20.0, s1)
    val s2 = snapshots.save(EventType.MOTION, 200, byteArrayOf(2))
    store.startEvent(EventType.MOTION, 200, 10.0, s2)
    assertEquals(404, call("DELETE", "/api/events/9999", cookie = cookie).status)

    val delete = call("DELETE", "/api/events/$e1", cookie = cookie)
    assertEquals(200, delete.status)
    assertEquals(true, delete.json().getBoolean("ok"))
    assertNull(store.getEvent(e1))
    assertNull(snapshots.read(s1))
    assertEquals(404, call("GET", "/api/events/$e1/snapshot.jpg", cookie = cookie).status)

    val clear = call("POST", "/api/events/clear", cookie = cookie)
    assertEquals(200, clear.status)
    assertTrue(store.listEvents(10).isEmpty())
    assertNull(snapshots.read(s2))
    assertEquals(405, call("GET", "/api/events/clear", cookie = cookie).status)
  }

  @Test
  fun `evento ativo aparece no status e na lista`() {
    val cookie = login()
    frames.publish(byteArrayOf(9, 8, 7))
    now = 20_000
    coordinator.onSoundLevel(-1.0)
    now = 20_300
    coordinator.onSoundLevel(-1.0)

    val status = call("GET", "/api/status", cookie = cookie).json()
    val active = status.getJSONArray("activeEvents")
    assertEquals(1, active.length())
    assertEquals("sound", active.getJSONObject(0).getString("type"))
    assertEquals(20_000L, active.getJSONObject(0).getLong("startedAt"))

    val events = call("GET", "/api/events", cookie = cookie).json().getJSONArray("events")
    assertEquals(1, events.length())
    assertEquals(20_000L, events.getJSONObject(0).getLong("startedAt"))
    assertTrue(events.getJSONObject(0).isNull("endedAt"))
    assertTrue(events.getJSONObject(0).getBoolean("hasSnapshot"))
    val id = events.getJSONObject(0).getLong("id")
    val snapshot = call("GET", "/api/events/$id/snapshot.jpg", cookie = cookie)
    assertEquals(200, snapshot.status)
    assertArrayEquals(byteArrayOf(9, 8, 7), snapshot.body)
  }

  @Test
  fun `muda pin revoga sessoes antigas e mantem a atual`() {
    val cookie1 = login()
    val cookie2 = login()
    val res = call("POST", "/api/pin", """{"pin":"9876"}""", cookie1)
    assertEquals(200, res.status)
    assertTrue(res.json().getBoolean("ok"))
    val newCookie = res.setCookie().substringBefore(";")
    assertTrue(newCookie.startsWith("baba_session="))
    assertTrue(newCookie != cookie1)
    assertEquals("9876", store.getPin())

    assertEquals(401, call("GET", "/api/status", cookie = cookie1).status)
    assertEquals(401, call("GET", "/api/status", cookie = cookie2).status)
    assertEquals(200, call("GET", "/api/status", cookie = newCookie).status)
    assertEquals(401, call("POST", "/api/login", """{"pin":"1234"}""").status)
    assertEquals(200, call("POST", "/api/login", """{"pin":"9876"}""").status)
    assertEquals(400, call("POST", "/api/pin", """{"pin":"12ab"}""", newCookie).status)
    assertEquals(400, call("POST", "/api/pin", "{}", newCookie).status)
    assertEquals(405, call("GET", "/api/pin", cookie = newCookie).status)
  }

  @Test
  fun `frame jpeg exige sessao e retorna imagem ou 503`() {
    assertEquals(401, call("GET", "/api/frame.jpg").status)
    val cookie = login()
    val missing = call("GET", "/api/frame.jpg", cookie = cookie)
    assertEquals(503, missing.status)
    assertTrue(missing.json().has("error"))

    val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 10, 20, 0xFF.toByte(), 0xD9.toByte())
    frames.publish(jpeg)
    val frame = call("GET", "/api/frame.jpg", cookie = cookie)
    assertEquals(200, frame.status)
    assertEquals("image/jpeg", frame.headers.firstValue("Content-Type").get())
    assertEquals("no-store", frame.headers.firstValue("Cache-Control").get())
    assertArrayEquals(jpeg, frame.body)
  }

  @Test
  fun `mjpeg transmite quadros autenticados`() {
    val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    frames.publish(jpeg)

    val unauth = openSocket()
    unauth.getOutputStream().write("GET /stream.mjpg HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
    unauth.getOutputStream().flush()
    val unauthResp = readAll(unauth).toString(Charsets.ISO_8859_1)
    unauth.close()
    assertTrue(unauthResp.startsWith("HTTP/1.1 401"))
    assertTrue(unauthResp.contains("PIN"))

    val cookie = login()
    val socket = openSocket()
    socket.getOutputStream().write(
      "GET /stream.mjpg HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: $cookie\r\n\r\n".toByteArray(),
    )
    socket.getOutputStream().flush()
    val data = readUntil(socket, jpeg)
    socket.close()
    val text = data.toString(Charsets.ISO_8859_1)
    assertTrue(text.startsWith("HTTP/1.1 200 OK"))
    assertTrue(text.contains("Content-Type: multipart/x-mixed-replace; boundary=babaFrame"))
    assertTrue(text.contains("Cache-Control: no-store, no-cache, must-revalidate"))
    assertTrue(text.contains("--babaFrame\r\nContent-Type: image/jpeg"))
    assertTrue(text.contains("Content-Length: ${jpeg.size}"))
    assertTrue(indexOf(data, jpeg) >= 0)
  }

  private fun wsHandshake(cookie: String?): Socket {
    val socket = openSocket()
    val cookieHeader = if (cookie != null) "Cookie: $cookie\r\n" else ""
    val request = "GET /ws/audio HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\nUpgrade: websocket\r\n" +
      "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n" +
      cookieHeader + "\r\n"
    socket.getOutputStream().write(request.toByteArray())
    socket.getOutputStream().flush()
    return socket
  }

  @Test
  fun `websocket de audio rejeita sem sessao e transmite pcm autenticado`() {
    val unauth = wsHandshake(null)
    val resp = readAll(unauth).toString(Charsets.ISO_8859_1)
    unauth.close()
    assertTrue(resp.startsWith("HTTP/1.1 401"))

    val cookie = login()
    val socket = wsHandshake(cookie)
    val input = socket.getInputStream()
    val head = readHttpHead(input)
    assertTrue(head.startsWith("HTTP/1.1 101 Switching Protocols"))
    assertTrue(head.contains("Upgrade: websocket"))
    assertTrue(head.contains("Connection: Upgrade"))
    assertTrue(head.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))

    val pcm = ByteArray(320) { (it % 120).toByte() }
    audio.write(pcm)
    val header = readFully(input, 2)
    assertEquals(0x82, header[0].toInt() and 0xFF)
    assertEquals(126, header[1].toInt() and 0xFF)
    val extended = readFully(input, 2)
    val length = ((extended[0].toInt() and 0xFF) shl 8) or (extended[1].toInt() and 0xFF)
    assertEquals(320, length)
    val payload = readFully(input, length)
    assertArrayEquals(pcm, payload)
    socket.close()
  }

  @Test
  fun `rota desconhecida e metodo errado`() {
    val cookie = login()
    assertEquals(404, call("GET", "/api/nao-existe", cookie = cookie).status)
    assertEquals(405, call("DELETE", "/api/status", cookie = cookie).status)
    assertEquals(405, call("GET", "/api/login").status)
    assertEquals(405, call("POST", "/api/frame.jpg", cookie = cookie).status)
  }
}
