package com.gestaobem.babaeletronica

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import br.com.babaeletronica.monitor.AudioBuffer
import br.com.babaeletronica.monitor.AuthManager
import br.com.babaeletronica.monitor.EventCoordinator
import br.com.babaeletronica.monitor.FileSnapshotStore
import br.com.babaeletronica.monitor.FrameHub
import br.com.babaeletronica.monitor.MonitorApi
import br.com.babaeletronica.monitor.MonitorServer
import br.com.babaeletronica.monitor.MonitorStore
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
  private lateinit var database: AndroidSqlDatabase
  private lateinit var store: MonitorStore
  private lateinit var snapshots: FileSnapshotStore
  private lateinit var frames: FrameHub
  private lateinit var audioBuffer: AudioBuffer
  private lateinit var coordinator: EventCoordinator
  private lateinit var camera: CameraEngine
  private lateinit var audio: AudioEngine
  private lateinit var controller: AndroidMonitorController
  private lateinit var runtimeState: SharedRuntimeState

  @Volatile private var server: MonitorServer? = null
  @Volatile private var serverUrl: String? = null
  @Volatile private var pinValue: String? = null
  @Volatile private var lastError: String? = null
  @Volatile private var started = false
  @Volatile private var stopping = false

  private var ticker: ScheduledExecutorService? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private val smallIconRes: Int by lazy {
    resources.getIdentifier("ic_stat_moon", "drawable", packageName).takeIf { it != 0 } ?: android.R.drawable.ic_menu_view
  }

  override fun onCreate() {
    super.onCreate()
    stopping = false
    MonitorRuntime.frames = null
    MonitorRuntime.controller = null
    createNotificationChannel()
    startForeground(NOTIFICATION_ID, buildNotification("Iniciando o monitor…"))
    MonitorRuntime.ui = MonitorRuntime.UiState(serviceAlive = true, starting = true)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WANTED, false).apply()
      stopSelf()
      return START_NOT_STICKY
    }
    if (!started) {
      started = true
      startMonitor()
    }
    return START_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun startMonitor() {
    if (!granted(Manifest.permission.CAMERA) || !granted(Manifest.permission.RECORD_AUDIO)) {
      fail("Permita câmera e microfone para ativar o monitor.")
      return
    }
    try {
      database = AndroidSqlDatabase(applicationContext)
      store = MonitorStore(database)
      pinValue = store.ensurePin { (1000 + SecureRandom().nextInt(9000)).toString() }
      snapshots = FileSnapshotStore(File(filesDir, "snapshots"))
      frames = FrameHub()
      MonitorRuntime.frames = frames
      audioBuffer = AudioBuffer(sampleRate = AudioEngine.SAMPLE_RATE, capacityBytes = AudioEngine.SAMPLE_RATE * 2 * 4)
      runtimeState = SharedRuntimeState().apply { monitoring = true }
      coordinator = EventCoordinator(
        store = store,
        snapshots = snapshots,
        initialSettings = store.loadSettings(),
        clock = { System.currentTimeMillis() },
        latestFrame = { frames.latest()?.jpeg },
      )
      camera = CameraEngine(applicationContext) { jpeg, grid ->
        frames.publish(jpeg)
        if (camera.consumeMotionReset()) coordinator.resetMotion()
        coordinator.onMotionGrid(grid)
      }
      controller = AndroidMonitorController(camera, runtimeState)
      MonitorRuntime.controller = controller
      audio = AudioEngine { pcm, levelDb ->
        audioBuffer.write(pcm)
        runtimeState.soundLevelDb = levelDb
        coordinator.onSoundLevel(levelDb)
      }

      val api = MonitorApi(
        store = store,
        snapshots = snapshots,
        assets = AssetWebAssets(assets),
        coordinator = coordinator,
        controller = controller,
        frames = frames,
        auth = AuthManager(
          pinProvider = { store.getPin() },
          clock = { System.currentTimeMillis() },
        ),
        clock = { System.currentTimeMillis() },
        startedAtMs = System.currentTimeMillis(),
        version = AppInfo.VERSION,
      )
      var bound: MonitorServer? = null
      var lastBindError: Exception? = null
      for (port in PORT_RANGE) {
        val candidate = MonitorServer(port, api, frames, audioBuffer, bindAddress = "0.0.0.0")
        try {
          candidate.start()
          bound = candidate
          break
        } catch (e: Exception) {
          lastBindError = e
        }
      }
      if (bound == null) {
        fail("Não consegui abrir a porta HTTP (${lastBindError?.message ?: "ocupada"}).")
        return
      }
      server = bound
      val host = findLanIpv4() ?: "127.0.0.1"
      serverUrl = "http://$host:${bound.port}"

      acquireLocks()
      audio.start()
      camera.start("back")
      ticker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "baba-status").apply { isDaemon = true }
      }.also { executor ->
        executor.scheduleAtFixedRate({ publishUi() }, 0, 500, TimeUnit.MILLISECONDS)
      }
      updateNotification("Ao vivo em $serverUrl")
      publishUi()
    } catch (e: Exception) {
      fail("Não foi possível iniciar o monitor: ${e.message ?: e.javaClass.simpleName}")
    }
  }

  private fun publishUi() {
    if (stopping) return
    runCatching {
      runtimeState.microphoneReady = audio.ready
      runtimeState.monitoring = true
      refreshBattery()
      MonitorRuntime.ui = MonitorRuntime.UiState(
        serviceAlive = true,
        starting = false,
        error = lastError,
        url = serverUrl,
        pin = pinValue,
        status = controller.runtimeStatus(),
      )
    }
  }

  private fun refreshBattery() {
    val manager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val percent = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    if (percent in 0..100) runtimeState.batteryPercent = percent
    val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    if (battery != null) {
      val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
      runtimeState.charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    }
  }

  private fun fail(message: String) {
    lastError = message
    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WANTED, false).commit()
    cleanup()
    started = false
    MonitorRuntime.ui = MonitorRuntime.UiState(serviceAlive = false, starting = false, error = message)
    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    stopSelf()
  }

  private fun cleanup() {
    stopping = true
    ticker?.shutdownNow()
    ticker = null
    runCatching { server?.stop() }
    server = null
    runCatching { if (::camera.isInitialized) camera.stop() }
    runCatching { if (::audio.isInitialized) audio.stop() }
    runCatching { if (::coordinator.isInitialized) coordinator.close() }
    runCatching { if (::database.isInitialized) database.close() }
    releaseLocks()
    MonitorRuntime.frames = null
    MonitorRuntime.controller = null
  }

  override fun onDestroy() {
    cleanup()
    val error = lastError
    MonitorRuntime.ui = if (error == null) {
      MonitorRuntime.UiState(serviceAlive = false)
    } else {
      MonitorRuntime.UiState(serviceAlive = false, error = error)
    }
    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    super.onDestroy()
  }

  private fun acquireLocks() {
    try {
      val power = getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baba:monitor").apply {
        setReferenceCounted(false)
        acquire()
      }
      val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
      wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "baba:stream").apply {
        setReferenceCounted(false)
        acquire()
      }
    } catch (_: Exception) {
      // sem wake lock o monitor ainda funciona enquanto a tela estiver ligada
    }
  }

  private fun releaseLocks() {
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    wakeLock = null
    wifiLock = null
  }

  private fun findLanIpv4(): String? {
    var fallback: String? = null
    val interfaces = try {
      NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    } catch (_: Exception) {
      emptyList()
    }
    val ordered = interfaces.filter { it.isUp && !it.isLoopback }.sortedBy { iface ->
      when {
        iface.name.startsWith("wlan") -> 0
        iface.name.startsWith("rmnet") || iface.name.startsWith("ccmni") -> 2
        else -> 1
      }
    }
    for (iface in ordered) {
      for (address in iface.inetAddresses.toList()) {
        if (address !is Inet4Address || address.isLoopbackAddress) continue
        val host = address.hostAddress ?: continue
        if (address.isSiteLocalAddress) return host
        if (fallback == null) fallback = host
      }
    }
    return fallback
  }

  private fun granted(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  private fun createNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val channel = NotificationChannel(CHANNEL_ID, "Monitoramento ao vivo", NotificationManager.IMPORTANCE_LOW).apply {
      description = "Mantém a câmera e o microfone ativos para o monitor."
      lockscreenVisibility = Notification.VISIBILITY_PRIVATE
      setShowBadge(false)
      enableVibration(false)
      setSound(null, null)
    }
    manager.createNotificationChannel(channel)
  }

  private fun buildNotification(text: String): Notification {
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val contentIntent = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      flags,
    )
    val stopIntent = PendingIntent.getService(
      this,
      1,
      Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
      flags,
    )
    return Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(smallIconRes)
      .setColor(0xFFFFC46B.toInt())
      .setContentTitle("Babá Eletrônica")
      .setContentText(text)
      .setContentIntent(contentIntent)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setCategory(Notification.CATEGORY_SERVICE)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setPriority(Notification.PRIORITY_LOW)
      .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Parar", stopIntent).build())
      .build()
  }

  private fun updateNotification(text: String) {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    manager.notify(NOTIFICATION_ID, buildNotification(text))
  }

  companion object {
    const val ACTION_START = "com.gestaobem.babaeletronica.action.START"
    const val ACTION_STOP = "com.gestaobem.babaeletronica.action.STOP"
    const val PREFS = "baba_prefs"
    const val KEY_WANTED = "wanted_running"
    private const val CHANNEL_ID = "baba_monitor"
    private const val NOTIFICATION_ID = 4127
    private val PORT_RANGE = 8080..8090
  }
}
