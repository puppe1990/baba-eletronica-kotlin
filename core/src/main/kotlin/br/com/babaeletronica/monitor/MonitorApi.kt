package br.com.babaeletronica.monitor

import org.json.JSONException
import org.json.JSONObject
import kotlin.math.round

interface MonitorController {
  fun runtimeStatus(): RuntimeStatus
  fun setTorch(on: Boolean): Boolean
  fun setCamera(facing: String): String
}

/**
 * Rotas HTTP do app: página web, API JSON autenticada por PIN e metadados.
 * Streams longos (MJPEG e WebSocket) ficam no [MonitorServer].
 */
class MonitorApi(
  private val store: MonitorStore,
  private val snapshots: SnapshotStore,
  private val assets: WebAssets,
  private val coordinator: EventCoordinator,
  private val controller: MonitorController,
  private val frames: FrameHub,
  val auth: AuthManager,
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val startedAtMs: Long = clock(),
  private val throttle: LoginThrottle = LoginThrottle(),
  private val version: String = "1.0.0",
) {
  private val lock = Any()
  private val eventIdPattern = Regex("^/api/events/(\\d+)$")
  private val eventSnapshotPattern = Regex("^/api/events/(\\d+)/snapshot\\.jpg$")

  fun isAuthenticated(request: HttpRequest): Boolean = auth.isValid(request.cookie(Cookies.SESSION))

  fun handle(request: HttpRequest): HttpResponse {
    val method = request.method.uppercase()
    val path = request.path
    return secured(route(method, path, request))
  }

  fun errorResponse(
    status: Int,
    message: String,
    headers: List<Pair<String, String>> = emptyList(),
  ): HttpResponse = secured(HttpResponse.json(status, jsonObject("error" to message), headers))

  fun secured(response: HttpResponse): HttpResponse {
    var out = response
    val headers = listOf(
      "X-Content-Type-Options" to "nosniff",
      "X-Frame-Options" to "DENY",
      "Referrer-Policy" to "no-referrer",
      "Permissions-Policy" to "camera=(), microphone=(), geolocation=()",
      "Content-Security-Policy" to
        "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; connect-src 'self' ws: wss:; " +
        "style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
    )
    for ((name, value) in headers) {
      if (out.header(name) == null) out = out.withHeader(name, value)
    }
    return out
  }

  private fun route(method: String, path: String, request: HttpRequest): HttpResponse {
    if (path == "/healthz") {
      if (method != "GET") return methodNotAllowed("GET")
      return HttpResponse.json(200, jsonObject("ok" to true, "app" to "baba-eletronica", "version" to version))
    }
    if (path == "/api/login") {
      if (method != "POST") return methodNotAllowed("POST")
      return login(request)
    }
    if (path.startsWith("/api/")) {
      if (!isAuthenticated(request)) return errorResponse(401, "Sessão expirada. Entre com o PIN.")
      return routeApi(method, path, request)
    }
    return routeStatic(method, path)
  }

  private fun routeStatic(method: String, path: String): HttpResponse {
    if (method != "GET") return methodNotAllowed("GET")
    if (path.contains("..") || path.contains('\\')) return errorResponse(404, "Não encontrado.")
    val key = if (path == "/") "index.html" else path.removePrefix("/")
    val asset = assets.get(key) ?: return errorResponse(404, "Não encontrado.")
    val cache = if (key.startsWith("icons/")) "public, max-age=86400" else "no-cache"
    return HttpResponse(
      status = 200,
      headers = listOf("Content-Type" to asset.contentType, "Cache-Control" to cache),
      body = asset.bytes,
    )
  }

  private fun routeApi(method: String, path: String, request: HttpRequest): HttpResponse {
    when (path) {
      "/api/logout" -> return if (method == "POST") logout(request) else methodNotAllowed("POST")
      "/api/status" -> return if (method == "GET") statusResponse() else methodNotAllowed("GET")
      "/api/settings" -> return if (method == "POST") updateSettings(request) else methodNotAllowed("POST")
      "/api/torch" -> return if (method == "POST") setTorch(request) else methodNotAllowed("POST")
      "/api/camera" -> return if (method == "POST") setCamera(request) else methodNotAllowed("POST")
      "/api/pin" -> return if (method == "POST") changePin(request) else methodNotAllowed("POST")
      "/api/events" -> return if (method == "GET") listEvents(request) else methodNotAllowed("GET")
      "/api/events/clear" -> return if (method == "POST") clearEvents() else methodNotAllowed("POST")
      "/api/frame.jpg" -> return if (method == "GET") currentFrame() else methodNotAllowed("GET")
    }

    val snapshotMatch = eventSnapshotPattern.matchEntire(path)
    if (snapshotMatch != null) {
      if (method != "GET") return methodNotAllowed("GET")
      return eventSnapshot(snapshotMatch.groupValues[1].toLongOrNull())
    }
    val eventMatch = eventIdPattern.matchEntire(path)
    if (eventMatch != null) {
      if (method != "DELETE") return methodNotAllowed("DELETE")
      return deleteEvent(eventMatch.groupValues[1].toLongOrNull())
    }
    return errorResponse(404, "Não encontrado.")
  }

  private fun methodNotAllowed(allow: String): HttpResponse =
    errorResponse(405, "Método não permitido.", listOf("Allow" to allow))

  private fun login(request: HttpRequest): HttpResponse {
    val body = parseJsonObject(request) ?: return errorResponse(400, "Envie um JSON válido.")
    val pin = body.opt("pin") as? String ?: return errorResponse(400, "Informe o PIN.")
    val ip = request.remoteAddress.ifBlank { "desconhecido" }
    val now = clock()
    if (throttle.isBlocked(ip, now)) {
      val retry = throttle.retryAfterSeconds(ip, now)
      return errorResponse(
        429,
        "Muitas tentativas. Aguarde $retry segundos.",
        listOf("Retry-After" to retry.toString()),
      )
    }
    val token = auth.login(pin)
    if (token == null) {
      throttle.recordFailure(ip, now)
      return errorResponse(401, "PIN incorreto.")
    }
    throttle.recordSuccess(ip)
    return HttpResponse.json(
      200,
      jsonObject("ok" to true),
      listOf("Set-Cookie" to Cookies.sessionCookie(token, auth.sessionTtlMs / 1000)),
    )
  }

  private fun logout(request: HttpRequest): HttpResponse {
    auth.revoke(request.cookie(Cookies.SESSION))
    return HttpResponse.json(
      200,
      jsonObject("ok" to true),
      listOf("Set-Cookie" to Cookies.sessionCookie("", 0)),
    )
  }

  private fun statusResponse(): HttpResponse {
    val settings = coordinator.settings
    val status = controller.runtimeStatus()
    val active = coordinator.activeEvents()
    val soundDb = round1(status.soundLevelDb.coerceIn(SoundLevel.FLOOR_DB, 0.0))
    val thresholdDb = round1(SoundLevel.thresholdDbForSensitivity(settings.soundSensitivity))
    val json = jsonObject(
      "monitoring" to status.monitoring,
      "camera" to status.cameraFacing,
      "torch" to status.torch,
      "cameraReady" to status.cameraReady,
      "microphoneReady" to status.microphoneReady,
      "soundLevelDb" to soundDb,
      "soundPercent" to round1(SoundLevel.levelPercent(soundDb)),
      "soundThresholdDb" to thresholdDb,
      "soundThresholdPercent" to round1(SoundLevel.levelPercent(thresholdDb)),
      "battery" to status.batteryPercent,
      "charging" to status.charging,
      "deviceName" to status.deviceName,
      "version" to status.version,
      "uptimeSec" to ((clock() - startedAtMs).coerceAtLeast(0L) / 1000L),
      "serverTime" to clock(),
      "settings" to settingsJson(settings),
      "activeEvents" to jsonArray(active.map { jsonObject("type" to it.type.wire, "startedAt" to it.startedAt) }),
    )
    return HttpResponse.json(200, json)
  }

  private fun settingsJson(settings: MonitorSettings): JSONObject = jsonObject(
    "soundDetection" to settings.soundDetection,
    "motionDetection" to settings.motionDetection,
    "soundSensitivity" to settings.soundSensitivity,
    "motionSensitivity" to settings.motionSensitivity,
    "soundAlert" to settings.soundAlert,
    "motionAlert" to settings.motionAlert,
  )

  private fun updateSettings(request: HttpRequest): HttpResponse {
    val body = parseJsonObject(request) ?: return errorResponse(400, "Envie um JSON válido.")
    var next = coordinator.settings
    for (key in body.keys()) {
      when (key) {
        "soundDetection" -> next = next.copy(
          soundDetection = body.strictBoolean(key) ?: return invalidSetting(key),
        )
        "motionDetection" -> next = next.copy(
          motionDetection = body.strictBoolean(key) ?: return invalidSetting(key),
        )
        "soundSensitivity" -> next = next.copy(
          soundSensitivity = body.strictPercent(key) ?: return invalidSetting(key),
        )
        "motionSensitivity" -> next = next.copy(
          motionSensitivity = body.strictPercent(key) ?: return invalidSetting(key),
        )
        "soundAlert" -> next = next.copy(
          soundAlert = body.strictBoolean(key) ?: return invalidSetting(key),
        )
        "motionAlert" -> next = next.copy(
          motionAlert = body.strictBoolean(key) ?: return invalidSetting(key),
        )
        else -> return errorResponse(400, "Configuração desconhecida: $key")
      }
    }
    val valid = next.validated()
    synchronized(lock) {
      store.saveSettings(valid)
      coordinator.applySettings(valid)
    }
    return statusResponse()
  }

  private fun invalidSetting(key: String): HttpResponse =
    errorResponse(400, "Valor inválido para $key.")

  private fun setTorch(request: HttpRequest): HttpResponse {
    val body = parseJsonObject(request) ?: return errorResponse(400, "Envie um JSON válido.")
    val on = body.opt("on") as? Boolean ?: return errorResponse(400, "Informe on como booleano.")
    return try {
      controller.setTorch(on)
      statusResponse()
    } catch (_: RuntimeException) {
      errorResponse(503, "Não foi possível controlar a lanterna agora.")
    }
  }

  private fun setCamera(request: HttpRequest): HttpResponse {
    val body = parseJsonObject(request) ?: return errorResponse(400, "Envie um JSON válido.")
    val facing = body.opt("facing") as? String ?: return errorResponse(400, "Informe facing como front ou back.")
    if (facing != "front" && facing != "back") {
      return errorResponse(400, "Informe facing como front ou back.")
    }
    return try {
      controller.setCamera(facing)
      statusResponse()
    } catch (_: RuntimeException) {
      errorResponse(503, "Não foi possível trocar a câmera agora.")
    }
  }

  private fun changePin(request: HttpRequest): HttpResponse {
    val body = parseJsonObject(request) ?: return errorResponse(400, "Envie um JSON válido.")
    val pin = body.opt("pin") as? String ?: return errorResponse(400, "Informe o novo PIN.")
    if (!PIN_PATTERN.matches(pin)) return errorResponse(400, "O PIN deve ter de 4 a 6 dígitos.")
    synchronized(lock) {
      store.setPin(pin)
      auth.revokeAll()
      val token = auth.createSession()
      return HttpResponse.json(
        200,
        jsonObject("ok" to true),
        listOf("Set-Cookie" to Cookies.sessionCookie(token, auth.sessionTtlMs / 1000)),
      )
    }
  }

  private fun listEvents(request: HttpRequest): HttpResponse {
    val limit = request.query["limit"]?.let { it.toIntOrNull() ?: return errorResponse(400, "Parâmetro limit inválido.") } ?: 30
    if (limit !in 1..MonitorStore.MAX_PAGE_SIZE) {
      return errorResponse(400, "Parâmetro limit inválido.")
    }
    val before = request.query["before"]?.let {
      it.toLongOrNull()?.takeIf { value -> value > 0 } ?: return errorResponse(400, "Parâmetro before inválido.")
    }
    val rows = store.listEvents(limit + 1, before)
    val hasMore = rows.size > limit
    val events = rows.take(limit).map { event ->
      jsonObject(
        "id" to event.id,
        "type" to event.type.wire,
        "startedAt" to event.startedAt,
        "endedAt" to event.endedAt,
        "durationMs" to event.durationMs,
        "peak" to round1(event.peak),
        "hasSnapshot" to (event.snapshot != null),
      )
    }
    return HttpResponse.json(200, jsonObject("events" to jsonArray(events), "hasMore" to hasMore))
  }

  private fun eventSnapshot(id: Long?): HttpResponse {
    val event = id?.let { store.getEvent(it) } ?: return errorResponse(404, "Evento não encontrado.")
    val name = event.snapshot ?: return errorResponse(404, "Evento sem snapshot.")
    val bytes = snapshots.read(name) ?: return errorResponse(404, "Snapshot não encontrado.")
    return HttpResponse(
      status = 200,
      headers = listOf(
        "Content-Type" to "image/jpeg",
        "Cache-Control" to "private, max-age=3600",
      ),
      body = bytes,
    )
  }

  private fun deleteEvent(id: Long?): HttpResponse {
    val event = id?.let { store.getEvent(it) } ?: return errorResponse(404, "Evento não encontrado.")
    store.deleteEvent(event.id)
    if (event.snapshot != null) snapshots.delete(event.snapshot)
    return HttpResponse.json(200, jsonObject("ok" to true))
  }

  private fun clearEvents(): HttpResponse {
    val removed = store.deleteAllEvents()
    removed.forEach { snapshots.delete(it) }
    return HttpResponse.json(200, jsonObject("ok" to true))
  }

  private fun currentFrame(): HttpResponse {
    val frame = frames.latest() ?: return errorResponse(503, "Câmera sem imagem no momento.")
    return HttpResponse(
      status = 200,
      headers = listOf(
        "Content-Type" to "image/jpeg",
        "Cache-Control" to "no-store",
      ),
      body = frame.jpeg,
    )
  }

  private fun parseJsonObject(request: HttpRequest): JSONObject? {
    val text = request.bodyText()
    if (text.isBlank()) return null
    return try {
      JSONObject(text)
    } catch (_: JSONException) {
      null
    }
  }

  private fun JSONObject.strictBoolean(key: String): Boolean? = opt(key) as? Boolean

  private fun JSONObject.strictPercent(key: String): Int? {
    val number = opt(key) as? Number ?: return null
    val value = number.toDouble()
    if (!value.isFinite() || value % 1.0 != 0.0 || value < 0.0 || value > 100.0) return null
    return value.toInt()
  }

  private fun round1(value: Double): Double = round(value * 10.0) / 10.0

  companion object {
    private val PIN_PATTERN = Regex("^\\d{4,6}$")
  }
}
