package br.com.babaeletronica.monitor

class MonitorStore(private val db: SqlDatabase) {
  init {
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS events (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        type TEXT NOT NULL,
        started_at INTEGER NOT NULL,
        ended_at INTEGER,
        peak REAL NOT NULL,
        snapshot TEXT
      )
      """.trimIndent(),
    )
    db.exec("CREATE INDEX IF NOT EXISTS idx_events_started ON events(started_at DESC, id DESC)")
    db.exec("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
  }

  @Synchronized
  fun loadSettings(): MonitorSettings {
    val defaults = MonitorSettings()
    val stored = db.query("SELECT key, value FROM settings").associate { it["key"] to it["value"] }
    return MonitorSettings(
      soundDetection = parseBool(stored["sound_detection"], defaults.soundDetection),
      motionDetection = parseBool(stored["motion_detection"], defaults.motionDetection),
      soundSensitivity = parseSensitivity(stored["sound_sensitivity"], defaults.soundSensitivity),
      motionSensitivity = parseSensitivity(stored["motion_sensitivity"], defaults.motionSensitivity),
      soundAlert = parseBool(stored["sound_alert"], defaults.soundAlert),
      motionAlert = parseBool(stored["motion_alert"], defaults.motionAlert),
    )
  }

  @Synchronized
  fun saveSettings(settings: MonitorSettings) {
    val valid = settings.validated()
    db.transaction {
      putSetting("sound_detection", valid.soundDetection.toString())
      putSetting("motion_detection", valid.motionDetection.toString())
      putSetting("sound_sensitivity", valid.soundSensitivity.toString())
      putSetting("motion_sensitivity", valid.motionSensitivity.toString())
      putSetting("sound_alert", valid.soundAlert.toString())
      putSetting("motion_alert", valid.motionAlert.toString())
    }
  }

  @Synchronized
  fun getPin(): String? = db.query("SELECT value FROM settings WHERE key = ?", listOf(PIN_KEY)).firstOrNull()?.get("value")

  @Synchronized
  fun setPin(pin: String) {
    require(PIN_REGEX.matches(pin)) { "O PIN deve ter de 4 a 6 dígitos." }
    putSetting(PIN_KEY, pin)
  }

  @Synchronized
  fun ensurePin(generate: () -> String): String {
    val current = getPin()
    if (current != null && PIN_REGEX.matches(current)) return current
    val created = generate()
    setPin(created)
    return created
  }

  @Synchronized
  fun startEvent(type: EventType, startedAt: Long, peak: Double, snapshot: String?): Long {
    return db.insert(
      "INSERT INTO events(type, started_at, ended_at, peak, snapshot) VALUES(?, ?, NULL, ?, ?)",
      listOf(type.wire, startedAt, peak, snapshot),
    )
  }

  @Synchronized
  fun finishEvent(id: Long, endedAt: Long, peak: Double) {
    db.exec("UPDATE events SET ended_at = ?, peak = ? WHERE id = ?", listOf(endedAt, peak, id))
  }

  @Synchronized
  fun getEvent(id: Long): MonitorEvent? =
    db.query(
      "SELECT id, type, started_at, ended_at, peak, snapshot FROM events WHERE id = ?",
      listOf(id),
    ).firstOrNull()?.toEvent()

  @Synchronized
  fun listEvents(limit: Int, beforeId: Long? = null): List<MonitorEvent> {
    val size = limit.coerceIn(0, MAX_PAGE_SIZE)
    if (size == 0) return emptyList()
    val rows = if (beforeId == null) {
      db.query(
        "SELECT id, type, started_at, ended_at, peak, snapshot FROM events ORDER BY started_at DESC, id DESC LIMIT ?",
        listOf(size),
      )
    } else {
      db.query(
        "SELECT id, type, started_at, ended_at, peak, snapshot FROM events WHERE id < ? ORDER BY started_at DESC, id DESC LIMIT ?",
        listOf(beforeId, size),
      )
    }
    return rows.mapNotNull { runCatching { it.toEvent() }.getOrNull() }
  }

  @Synchronized
  fun deleteEvent(id: Long): Boolean {
    if (getEvent(id) == null) return false
    db.exec("DELETE FROM events WHERE id = ?", listOf(id))
    return true
  }

  /** Remove os eventos mais antigos, mantendo os [keep] mais recentes. */
  @Synchronized
  fun pruneEvents(keep: Int = MAX_EVENTS): List<String> {
    val keepCount = keep.coerceAtLeast(0)
    val rows = db.query(
      "SELECT id, snapshot FROM events ORDER BY started_at DESC, id DESC LIMIT -1 OFFSET ?",
      listOf(keepCount),
    )
    if (rows.isEmpty()) return emptyList()
    db.transaction {
      rows.forEach { db.exec("DELETE FROM events WHERE id = ?", listOf(it["id"]!!.toLong())) }
    }
    return rows.mapNotNull { it["snapshot"] }
  }

  /** Apaga o histórico e devolve os nomes dos snapshots que ficaram órfãos. */
  @Synchronized
  fun deleteAllEvents(): List<String> {
    val snapshots = db.query("SELECT snapshot FROM events WHERE snapshot IS NOT NULL").mapNotNull { it["snapshot"] }
    db.exec("DELETE FROM events")
    return snapshots
  }

  private fun putSetting(key: String, value: String) {
    // INSERT OR REPLACE em vez de UPSERT (ON CONFLICT): o Android 10 traz SQLite 3.22,
    // anterior à sintaxe de UPSERT (3.24).
    db.exec(SETTING_WRITE_SQL, listOf(key, value))
  }

  private fun Map<String, String?>.toEvent(): MonitorEvent? {
    val id = this["id"]?.toLongOrNull() ?: return null
    val type = EventType.fromWire(this["type"] ?: return null) ?: return null
    val startedAt = this["started_at"]?.toLongOrNull() ?: return null
    val peak = this["peak"]?.toDoubleOrNull() ?: 0.0
    return MonitorEvent(
      id = id,
      type = type,
      startedAt = startedAt,
      endedAt = this["ended_at"]?.toLongOrNull(),
      peak = peak,
      snapshot = this["snapshot"]?.takeIf { it.isNotBlank() },
    )
  }

  private fun parseBool(raw: String?, default: Boolean): Boolean = when (raw) {
    "true" -> true
    "false" -> false
    else -> default
  }

  private fun parseSensitivity(raw: String?, default: Int): Int =
    raw?.toIntOrNull()?.coerceIn(MonitorSettings.MIN_SENSITIVITY, MonitorSettings.MAX_SENSITIVITY) ?: default

  companion object {
    const val MAX_EVENTS = 300
    const val MAX_PAGE_SIZE = 200
    const val SETTING_WRITE_SQL = "INSERT OR REPLACE INTO settings(key, value) VALUES(?, ?)"
    private const val PIN_KEY = "pin"
    private val PIN_REGEX = Regex("^\\d{4,6}$")
  }
}
