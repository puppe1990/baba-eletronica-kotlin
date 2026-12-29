package br.com.babaeletronica.monitor

data class Nv21Frame(val width: Int, val height: Int, val bytes: ByteArray)

/**
 * Gira (0/90/180/270°, sentido horário) e opcionalmente espelha horizontalmente
 * um quadro NV21. O plano Y e os pares VU são transformados juntos.
 */
fun rotateNv21(
  nv21: ByteArray,
  width: Int,
  height: Int,
  rotationDegrees: Int,
  mirror: Boolean,
): Nv21Frame {
  require(rotationDegrees == 0 || rotationDegrees == 90 || rotationDegrees == 180 || rotationDegrees == 270) {
    "Rotação inválida: $rotationDegrees"
  }
  require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) {
    "Dimensões NV21 precisam ser pares e positivas."
  }
  val expected = width * height * 3 / 2
  require(nv21.size >= expected) { "Buffer NV21 menor que o esperado ($expected)." }

  val rotated = rotationDegrees == 90 || rotationDegrees == 270
  val outWidth = if (rotated) height else width
  val outHeight = if (rotated) width else height
  val out = ByteArray(expected)
  val ySize = width * height
  val outYSize = outWidth * outHeight

  for (sy in 0 until height) {
    for (sx in 0 until width) {
      var dx: Int
      var dy: Int
      when (rotationDegrees) {
        0 -> { dx = sx; dy = sy }
        90 -> { dx = height - 1 - sy; dy = sx }
        180 -> { dx = width - 1 - sx; dy = height - 1 - sy }
        else -> { dx = sy; dy = width - 1 - sx }
      }
      if (mirror) dx = outWidth - 1 - dx
      out[dy * outWidth + dx] = nv21[sy * width + sx]
    }
  }

  val cw = width / 2
  val ch = height / 2
  val outCw = outWidth / 2
  for (cy in 0 until ch) {
    for (cx in 0 until cw) {
      var dcx: Int
      var dcy: Int
      when (rotationDegrees) {
        0 -> { dcx = cx; dcy = cy }
        90 -> { dcx = ch - 1 - cy; dcy = cx }
        180 -> { dcx = cw - 1 - cx; dcy = ch - 1 - cy }
        else -> { dcx = cy; dcy = cw - 1 - cx }
      }
      if (mirror) dcx = outCw - 1 - dcx
      val src = ySize + (cy * cw + cx) * 2
      val dst = outYSize + (dcy * outCw + dcx) * 2
      out[dst] = nv21[src]
      out[dst + 1] = nv21[src + 1]
    }
  }
  return Nv21Frame(outWidth, outHeight, out)
}

/** Reduz o plano Y para uma grade gridWidth x gridHeight pela média de cada bloco. */
fun sampleLumaGrid(
  nv21: ByteArray,
  width: Int,
  height: Int,
  gridWidth: Int = MotionDetector.GRID_WIDTH,
  gridHeight: Int = MotionDetector.GRID_HEIGHT,
): FloatArray {
  require(width > 0 && height > 0) { "Dimensões inválidas." }
  require(gridWidth in 1..width && gridHeight in 1..height) { "Grade maior que a imagem." }
  require(nv21.size >= width * height) { "Buffer NV21 menor que o plano Y." }
  val grid = FloatArray(gridWidth * gridHeight)
  for (gy in 0 until gridHeight) {
    val y0 = gy * height / gridHeight
    val y1 = maxOf(y0 + 1, (gy + 1) * height / gridHeight)
    for (gx in 0 until gridWidth) {
      val x0 = gx * width / gridWidth
      val x1 = maxOf(x0 + 1, (gx + 1) * width / gridWidth)
      var sum = 0L
      var count = 0
      for (y in y0 until y1) {
        val row = y * width
        for (x in x0 until x1) {
          sum += nv21[row + x].toInt() and 0xFF
          count++
        }
      }
      grid[gy * gridWidth + gx] = if (count == 0) 0f else (sum.toDouble() / count).toFloat()
    }
  }
  return grid
}
