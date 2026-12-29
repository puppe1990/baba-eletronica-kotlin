package com.gestaobem.babaeletronica

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import br.com.babaeletronica.monitor.MonitorController
import br.com.babaeletronica.monitor.RuntimeStatus
import java.util.Locale

class MainActivity : Activity() {
  private val ink = Color.parseColor("#0A1020")
  private val inkDeep = Color.parseColor("#070B16")
  private val surface = Color.parseColor("#121A30")
  private val surfaceRaised = Color.parseColor("#18223C")
  private val paper = Color.parseColor("#F5F1E8")
  private val muted = Color.parseColor("#A3AEC4")
  private val faint = Color.parseColor("#7A859D")
  private val amber = Color.parseColor("#FFC46B")
  private val amberInk = Color.parseColor("#1C1306")
  private val line = Color.argb(22, 255, 255, 255)

  private lateinit var statusPill: TextView
  private lateinit var statusTitle: TextView
  private lateinit var statusSubtitle: TextView
  private lateinit var errorCard: TextView
  private lateinit var infoGroup: LinearLayout
  private lateinit var introText: TextView
  private lateinit var urlText: TextView
  private lateinit var pinText: TextView
  private lateinit var previewImage: ImageView
  private lateinit var previewPlaceholder: TextView
  private lateinit var primaryButton: Button
  private lateinit var torchButton: Button
  private lateinit var cameraButton: Button
  private lateinit var copyButton: Button

  private var lastFrameSequence = -1L
  private val handler = Handler(Looper.getMainLooper())
  private val refreshTask = object : Runnable {
    override fun run() {
      render()
      handler.postDelayed(this, 500L)
    }
  }
  private val prefs by lazy { getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.statusBarColor = ink
    window.navigationBarColor = ink
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    setContentView(buildContent())
    render()
  }

  override fun onResume() {
    super.onResume()
    handler.removeCallbacks(refreshTask)
    refreshTask.run()
    if (prefs.getBoolean(MonitorService.KEY_WANTED, false) && hasPermissions() && !MonitorRuntime.ui.serviceAlive) {
      startMonitorService()
    }
  }

  override fun onPause() {
    handler.removeCallbacks(refreshTask)
    super.onPause()
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  private fun buildContent(): View {
    val root = ScrollView(this).apply {
      isFillViewport = true
      background = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.parseColor("#0D162B"), inkDeep),
      )
      overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    val column = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(20), dp(18), dp(20), dp(30))
    }
    root.addView(column, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    column.addView(buildHeader())
    column.addView(buildHeroCard(), topMargin(dp(16)))
    column.addView(buildPreviewCard(), topMargin(dp(14)))
    column.addView(buildPrimaryButton(), topMargin(dp(14)))
    column.addView(buildSecondaryRow(), topMargin(dp(10)))
    column.addView(buildTipCard(), topMargin(dp(14)))
    column.addView(TextView(this).apply {
      text = "Eventos, PIN e ajustes ficam salvos no SQLite deste aparelho."
      textSize = 11.5f
      setTextColor(faint)
      gravity = Gravity.CENTER
      setLineSpacing(0f, 1.25f)
      setPadding(dp(10), 0, dp(10), 0)
    }, topMargin(dp(16)))
    return root
  }

  private fun buildHeader(): View {
    val row = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    val icon = ImageView(this).apply {
      val id = resources.getIdentifier("ic_launcher", "mipmap", packageName)
      if (id != 0) setImageResource(id)
      scaleType = ImageView.ScaleType.CENTER_CROP
    }
    row.addView(icon, LinearLayout.LayoutParams(dp(46), dp(46)))
    val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    titles.addView(TextView(this).apply {
      text = "Babá Eletrônica"
      textSize = 24f
      typeface = Typeface.create("serif", Typeface.BOLD)
      setTextColor(paper)
      includeFontPadding = false
    })
    titles.addView(TextView(this).apply {
      text = "Monitor pela câmera deste celular"
      textSize = 12f
      setTextColor(muted)
      setPadding(0, dp(3), 0, 0)
    })
    row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
    statusPill = TextView(this).apply {
      textSize = 11f
      typeface = Typeface.DEFAULT_BOLD
      gravity = Gravity.CENTER
      setPadding(dp(11), dp(6), dp(11), dp(6))
      includeFontPadding = false
    }
    row.addView(statusPill)
    return row
  }

  private fun buildHeroCard(): View {
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = rounded(surface, 24, line, 1)
      setPadding(dp(18), dp(18), dp(18), dp(18))
      elevation = dp(4).toFloat()
    }
    statusTitle = TextView(this).apply {
      textSize = 22f
      typeface = Typeface.create("serif", Typeface.BOLD)
      setTextColor(paper)
      includeFontPadding = false
    }
    statusSubtitle = TextView(this).apply {
      textSize = 13f
      setTextColor(muted)
      setLineSpacing(0f, 1.25f)
      setPadding(0, dp(6), 0, 0)
    }
    card.addView(statusTitle)
    card.addView(statusSubtitle)

    errorCard = TextView(this).apply {
      textSize = 13f
      setTextColor(Color.parseColor("#FFC4BB"))
      background = rounded(Color.argb(24, 255, 147, 132), 14, Color.argb(48, 255, 147, 132), 1)
      setPadding(dp(12), dp(10), dp(12), dp(10))
      setLineSpacing(0f, 1.25f)
      visibility = View.GONE
    }
    card.addView(errorCard, topMargin(dp(12)))

    introText = TextView(this).apply {
      text = "Toque em Ativar monitoramento. O S9 vira a câmera e o microfone do quarto, e você abre o link no Safari do iPhone."
      textSize = 13.5f
      setTextColor(muted)
      setLineSpacing(0f, 1.3f)
    }
    card.addView(introText, topMargin(dp(14)))

    infoGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    infoGroup.addView(View(this).apply { setBackgroundColor(Color.argb(20, 255, 255, 255)) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { bottomMargin = dp(14) })
    infoGroup.addView(sectionLabel("ABRA NO IPHONE"))
    urlText = TextView(this).apply {
      textSize = 20f
      typeface = Typeface.MONOSPACE
      setTextColor(paper)
      setTextIsSelectable(true)
      setPadding(0, dp(4), 0, 0)
    }
    infoGroup.addView(urlText)

    val pinRow = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.BOTTOM
    }
    val pinColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    pinColumn.addView(sectionLabel("PIN DE ACESSO"))
    pinText = TextView(this).apply {
      textSize = 32f
      typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      setTextColor(amber)
      letterSpacing = 0.14f
      includeFontPadding = false
      setPadding(0, dp(4), 0, 0)
    }
    pinColumn.addView(pinText)
    pinRow.addView(pinColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    copyButton = Button(this).apply {
      text = "Copiar link"
      isAllCaps = false
      textSize = 13f
      typeface = Typeface.DEFAULT_BOLD
      setTextColor(amber)
      background = rounded(Color.argb(26, 255, 196, 107), 13, Color.argb(64, 255, 196, 107), 1)
      minHeight = 0
      minimumHeight = 0
      minWidth = 0
      minimumWidth = 0
      includeFontPadding = false
      stateListAnimator = null
      setPadding(dp(16), 0, dp(16), 0)
      setOnClickListener { copyLink() }
    }
    pinRow.addView(copyButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(12) })
    infoGroup.addView(pinRow, topMargin(dp(14)))
    infoGroup.addView(TextView(this).apply {
      text = "Digite o PIN no Safari quando o app pedir. O link funciona só na mesma rede Wi-Fi."
      textSize = 12f
      setTextColor(muted)
      setLineSpacing(0f, 1.25f)
    }, topMargin(dp(10)))
    card.addView(infoGroup, topMargin(dp(14)))
    return card
  }

  private fun buildPreviewCard(): View {
    val frame = FrameLayout(this).apply {
      background = rounded(Color.parseColor("#04070E"), 22, line, 1)
      clipToOutline = true
    }
    previewImage = ImageView(this).apply {
      scaleType = ImageView.ScaleType.FIT_CENTER
      visibility = View.GONE
    }
    frame.addView(previewImage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    previewPlaceholder = TextView(this).apply {
      text = "A câmera aparece aqui quando o monitor está ativo."
      textSize = 13f
      setTextColor(muted)
      gravity = Gravity.CENTER
      setLineSpacing(0f, 1.3f)
      setPadding(dp(28), dp(20), dp(28), dp(20))
    }
    frame.addView(previewPlaceholder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    return frame.also { it.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(214)) }
  }

  private fun buildPrimaryButton(): Button {
    primaryButton = Button(this).apply {
      isAllCaps = false
      textSize = 16f
      typeface = Typeface.DEFAULT_BOLD
      includeFontPadding = false
      minHeight = 0
      minimumHeight = 0
      minWidth = 0
      minimumWidth = 0
      stateListAnimator = null
      setPadding(0, 0, 0, 0)
      setOnClickListener { onPrimaryClick() }
    }
    return primaryButton.also {
      it.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54))
    }
  }

  private fun buildSecondaryRow(): View {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    torchButton = secondaryButton("Lanterna").apply {
      setOnClickListener {
        val target = !(MonitorRuntime.ui.status?.torch ?: false)
        runControllerAction { controller -> controller.setTorch(target) }
      }
    }
    cameraButton = secondaryButton("Trocar câmera").apply {
      setOnClickListener {
        val current = MonitorRuntime.ui.status?.cameraFacing ?: "back"
        val target = if (current == "front") "back" else "front"
        runControllerAction { controller -> controller.setCamera(target) }
      }
    }
    row.addView(torchButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(5) })
    row.addView(cameraButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(5) })
    return row
  }

  private fun secondaryButton(label: String): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 13.5f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(paper)
    background = rounded(surfaceRaised, 15, line, 1)
    minHeight = 0
    minimumHeight = 0
    minWidth = 0
    minimumWidth = 0
    includeFontPadding = false
    stateListAnimator = null
    setPadding(0, 0, 0, 0)
  }

  private fun buildTipCard(): View = TextView(this).apply {
    text = "Dica: deixe o S9 na tomada e no Wi-Fi. O monitor continua com a tela apagada; para parar, use o botão acima ou a notificação."
    textSize = 12.5f
    setTextColor(muted)
    setLineSpacing(0f, 1.35f)
    background = rounded(Color.argb(9, 255, 255, 255), 16, Color.argb(16, 255, 255, 255), 1)
    setPadding(dp(14), dp(12), dp(14), dp(12))
  }

  private fun sectionLabel(text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 10.5f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(amber)
    letterSpacing = 0.12f
    includeFontPadding = false
  }

  private fun render() {
    val ui = MonitorRuntime.ui
    val status = ui.status
    val error = ui.error
    val starting = ui.starting || (ui.serviceAlive && status == null)
    val running = ui.serviceAlive && status != null && error == null

    val pillText: String
    val pillBg: Int
    val pillFg: Int
    when {
      error != null -> {
        pillText = "Erro"
        pillBg = Color.argb(24, 255, 147, 132)
        pillFg = Color.parseColor("#FFC4BB")
      }
      starting -> {
        pillText = "Iniciando"
        pillBg = Color.argb(24, 255, 196, 107)
        pillFg = Color.parseColor("#FFE0AE")
      }
      running && status?.cameraReady == false -> {
        pillText = "Sem câmera"
        pillBg = Color.argb(24, 255, 196, 107)
        pillFg = Color.parseColor("#FFE0AE")
      }
      running -> {
        pillText = "Ao vivo"
        pillBg = Color.argb(24, 143, 227, 192)
        pillFg = Color.parseColor("#C3F3E0")
      }
      else -> {
        pillText = "Pausado"
        pillBg = Color.argb(18, 255, 255, 255)
        pillFg = muted
      }
    }
    statusPill.text = "●  $pillText"
    statusPill.setTextColor(pillFg)
    statusPill.background = rounded(pillBg, 18, Color.argb(34, 255, 255, 255), 1)

    when {
      error != null -> {
        statusTitle.text = "Não deu para iniciar"
        statusSubtitle.text = "Confira o detalhe abaixo e tente de novo."
      }
      starting -> {
        statusTitle.text = "Preparando o monitor…"
        statusSubtitle.text = "Ligando câmera, microfone e a página web."
      }
      running && status != null -> {
        statusTitle.text = if (status.cameraReady) "Monitorando" else "Monitorando sem câmera"
        statusSubtitle.text = monitorLine(status)
      }
      else -> {
        statusTitle.text = "Monitor pausado"
        statusSubtitle.text = "A câmera e o microfone ficam desligados até você ativar."
      }
    }

    errorCard.visibility = if (error != null) View.VISIBLE else View.GONE
    errorCard.text = error ?: ""

    val showInfo = ui.url != null && ui.pin != null && (ui.serviceAlive || starting)
    infoGroup.visibility = if (showInfo) View.VISIBLE else View.GONE
    introText.visibility = if (showInfo) View.GONE else View.VISIBLE
    if (showInfo) {
      urlText.text = ui.url
      pinText.text = formatPin(ui.pin ?: "")
    }
    copyButton.isEnabled = ui.url != null
    copyButton.alpha = if (ui.url != null) 1f else 0.45f

    val frame = MonitorRuntime.latestFrame()
    if (frame != null && frame.sequence != lastFrameSequence) {
      val bitmap = runCatching { BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) }.getOrNull()
      if (bitmap != null) {
        previewImage.setImageBitmap(bitmap)
        previewImage.visibility = View.VISIBLE
        previewPlaceholder.visibility = View.GONE
        lastFrameSequence = frame.sequence
      }
    }
    if (!ui.serviceAlive || frame == null) {
      if (!ui.serviceAlive) {
        previewImage.setImageDrawable(null)
        previewImage.visibility = View.GONE
        previewPlaceholder.visibility = View.VISIBLE
        lastFrameSequence = -1L
      }
      previewPlaceholder.text = when {
        error != null -> "O monitor está parado."
        starting -> "Abrindo a câmera…"
        running && status?.cameraReady == false -> "Câmera indisponível. Feche outro app que esteja usando a câmera."
        running -> "Abrindo a câmera…"
        else -> "A câmera aparece aqui quando o monitor está ativo."
      }
    } else {
      previewPlaceholder.visibility = View.GONE
      previewImage.visibility = View.VISIBLE
    }

    val showStop = ui.serviceAlive || starting
    primaryButton.text = if (showStop) "Pausar monitoramento" else "Ativar monitoramento"
    primaryButton.background = rounded(
      if (showStop) surfaceRaised else amber,
      18,
      if (showStop) line else 0,
      1,
    )
    primaryButton.setTextColor(if (showStop) paper else amberInk)

    val torchAvailable = running && status?.cameraReady == true && status.cameraFacing == "back"
    val cameraAvailable = running && status?.cameraReady == true
    torchButton.isEnabled = torchAvailable
    torchButton.alpha = if (torchAvailable) 1f else 0.4f
    torchButton.text = if (status?.torch == true) "Lanterna ligada" else "Lanterna"
    torchButton.setTextColor(if (status?.torch == true) amber else paper)
    cameraButton.isEnabled = cameraAvailable
    cameraButton.alpha = if (cameraAvailable) 1f else 0.4f
  }

  private fun monitorLine(status: RuntimeStatus): String {
    val parts = ArrayList<String>()
    if (!status.cameraReady) parts.add("câmera indisponível")
    if (!status.microphoneReady) parts.add("microfone indisponível")
    parts.add("câmera ${if (status.cameraFacing == "front") "frontal" else "traseira"}")
    parts.add("som ${formatDb(status.soundLevelDb)}")
    val battery = status.batteryPercent
    if (battery != null) {
      parts.add("bateria $battery%" + if (status.charging == true) " (carregando)" else "")
    }
    return parts.joinToString(" · ")
  }

  private fun formatDb(value: Double): String =
    String.format(Locale.forLanguageTag("pt-BR"), "%.1f dB", value)

  private fun formatPin(pin: String): String = pin.toCharArray().joinToString(" ")

  private fun onPrimaryClick() {
    if (MonitorRuntime.ui.serviceAlive) stopMonitor() else startFlow()
  }

  private fun startFlow() {
    if (!hasPermissions()) {
      val askedBefore = prefs.getBoolean(KEY_ASKED, false)
      val canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) ||
        shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
      if (askedBefore && !canAskAgain) {
        openAppSettings()
        return
      }
      prefs.edit().putBoolean(KEY_ASKED, true).apply()
      requestPermissions(REQUIRED_PERMISSIONS, REQUEST_PERMISSIONS)
      return
    }
    prefs.edit().putBoolean(MonitorService.KEY_WANTED, true).apply()
    startMonitorService()
  }

  private fun startMonitorService() {
    val intent = Intent(this, MonitorService::class.java).setAction(MonitorService.ACTION_START)
    startForegroundService(intent)
  }

  private fun stopMonitor() {
    prefs.edit().putBoolean(MonitorService.KEY_WANTED, false).apply()
    stopService(Intent(this, MonitorService::class.java))
  }

  private fun openAppSettings() {
    try {
      startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
    } catch (_: Exception) {
      Toast.makeText(this, "Abra as configurações do app e permita câmera e microfone.", Toast.LENGTH_LONG).show()
    }
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != REQUEST_PERMISSIONS) return
    if (hasPermissions()) {
      prefs.edit().putBoolean(MonitorService.KEY_WANTED, true).apply()
      startMonitorService()
    } else {
      Toast.makeText(this, "Sem câmera e microfone o monitor não consegue funcionar.", Toast.LENGTH_LONG).show()
      render()
    }
  }

  private fun hasPermissions(): Boolean =
    checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  private fun runControllerAction(action: (MonitorController) -> Unit) {
    val controller = MonitorRuntime.controller ?: return
    Thread({ runCatching { action(controller) } }, "baba-ui-action").start()
  }

  private fun copyLink() {
    val url = MonitorRuntime.ui.url ?: return
    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Babá Eletrônica", url))
    Toast.makeText(this, "Link copiado.", Toast.LENGTH_SHORT).show()
  }

  private fun rounded(fill: Int, radiusDp: Int, stroke: Int, strokeDp: Int): GradientDrawable =
    GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(radiusDp).toFloat()
      setColor(fill)
      if (stroke != 0) setStroke(dp(strokeDp), stroke)
    }

  private fun topMargin(margin: Int): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
      topMargin = margin
    }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

  companion object {
    private const val REQUEST_PERMISSIONS = 71
    private const val KEY_ASKED = "permission_asked"
    private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
  }
}
