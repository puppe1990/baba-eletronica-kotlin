package br.com.babaeletronica.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Nv21Test {
  private fun frame(width: Int, height: Int, y: IntArray, chroma: IntArray = IntArray(width * height / 2)): ByteArray {
    val out = ByteArray(width * height * 3 / 2)
    y.forEachIndexed { i, v -> out[i] = v.toByte() }
    chroma.forEachIndexed { i, v -> out[width * height + i] = v.toByte() }
    return out
  }

  private fun yValues(result: Nv21Frame): List<Int> =
    result.bytes.copyOfRange(0, result.width * result.height).map { it.toInt() and 0xFF }

  private fun chromaValues(result: Nv21Frame): List<Int> =
    result.bytes.copyOfRange(result.width * result.height, result.bytes.size).map { it.toInt() and 0xFF }

  @Test
  fun `rotaciona 2x2 em 90 180 e 270 graus`() {
    val input = frame(2, 2, intArrayOf(1, 2, 3, 4))
    assertEquals(listOf(3, 1, 4, 2), yValues(rotateNv21(input, 2, 2, 90, mirror = false)))
    assertEquals(listOf(4, 3, 2, 1), yValues(rotateNv21(input, 2, 2, 180, mirror = false)))
    assertEquals(listOf(2, 4, 1, 3), yValues(rotateNv21(input, 2, 2, 270, mirror = false)))
  }

  @Test
  fun `espelha horizontalmente sem girar`() {
    val input = frame(2, 2, intArrayOf(1, 2, 3, 4), intArrayOf(10, 11))
    val out = rotateNv21(input, 2, 2, 0, mirror = true)
    assertEquals(listOf(2, 1, 4, 3), yValues(out))
    assertEquals(listOf(10, 11), chromaValues(out))
  }

  @Test
  fun `troca largura e altura ao girar 90 graus e preserva pares VU`() {
    val input = frame(4, 2, intArrayOf(1, 2, 3, 4, 5, 6, 7, 8), intArrayOf(10, 11, 20, 21))
    val out = rotateNv21(input, 4, 2, 90, mirror = false)
    assertEquals(2, out.width)
    assertEquals(4, out.height)
    assertEquals(12, out.bytes.size)
    assertEquals(listOf(5, 1, 6, 2, 7, 3, 8, 4), yValues(out))
    assertEquals(listOf(10, 11, 20, 21), chromaValues(out))
  }

  @Test
  fun `gira 180 graus e espelha preservando crominancia`() {
    val input = frame(4, 2, intArrayOf(1, 2, 3, 4, 5, 6, 7, 8), intArrayOf(10, 11, 20, 21))
    val rotated = rotateNv21(input, 4, 2, 180, mirror = false)
    assertEquals(listOf(8, 7, 6, 5, 4, 3, 2, 1), yValues(rotated))
    assertEquals(listOf(20, 21, 10, 11), chromaValues(rotated))
    val mirrored = rotateNv21(input, 4, 2, 0, mirror = true)
    assertEquals(listOf(4, 3, 2, 1, 8, 7, 6, 5), yValues(mirrored))
    assertEquals(listOf(20, 21, 10, 11), chromaValues(mirrored))
  }

  @Test
  fun `rotacao 90 com espelho espelha linhas e colunas resultantes`() {
    val input = frame(2, 2, intArrayOf(1, 2, 3, 4))
    assertEquals(listOf(1, 3, 2, 4), yValues(rotateNv21(input, 2, 2, 90, mirror = true)))
  }

  @Test
  fun `nao modifica o buffer original`() {
    val input = frame(2, 2, intArrayOf(1, 2, 3, 4), intArrayOf(10, 11))
    val copy = input.copyOf()
    val out = rotateNv21(input, 2, 2, 90, mirror = false)
    assertArrayEquals(copy, input)
    assertArrayEquals(byteArrayOf(3, 1, 4, 2, 10, 11), out.bytes)
  }

  @Test
  fun `rejeita rotacao invalida e dimensoes impares`() {
    val input = frame(2, 2, intArrayOf(1, 2, 3, 4))
    assertThrows(IllegalArgumentException::class.java) { rotateNv21(input, 2, 2, 45, false) }
    assertThrows(IllegalArgumentException::class.java) { rotateNv21(ByteArray(6), 3, 2, 0, false) }
    assertThrows(IllegalArgumentException::class.java) { rotateNv21(ByteArray(3), 2, 2, 0, false) }
  }

  @Test
  fun `amostra grade de luma por media de blocos`() {
    val width = 4
    val height = 4
    val y = IntArray(16) { i ->
      val x = i % width
      val row = i / width
      if (x < 2 && row < 2) 0 else 200
    }
    val nv21 = frame(width, height, y)
    val grid = sampleLumaGrid(nv21, width, height, gridWidth = 2, gridHeight = 2)
    assertArrayEquals(floatArrayOf(0f, 200f, 200f, 200f), grid, 0.001f)
  }

  @Test
  fun `grade padrao tem 32 por 24 celulas`() {
    val width = 64
    val height = 48
    val nv21 = frame(width, height, IntArray(width * height) { 100 })
    val grid = sampleLumaGrid(nv21, width, height)
    assertEquals(32 * 24, grid.size)
    assertEquals(100f, grid.first(), 0.001f)
    assertEquals(100f, grid.last(), 0.001f)
  }

  @Test
  fun `rejeita buffer curto ou grade invalida`() {
    assertThrows(IllegalArgumentException::class.java) { sampleLumaGrid(ByteArray(10), 4, 4) }
    assertThrows(IllegalArgumentException::class.java) {
      sampleLumaGrid(ByteArray(24), 4, 4, gridWidth = 0, gridHeight = 2)
    }
  }
}
