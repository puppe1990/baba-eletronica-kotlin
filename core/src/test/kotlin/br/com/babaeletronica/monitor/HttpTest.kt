package br.com.babaeletronica.monitor

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class HttpTest {
  private fun parse(raw: String) = HttpParser.parse(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)), "192.168.1.9")

  @Test
  fun `faz parse de GET com query codificada`() {
    val req = parse("GET /api/events?limit=10&q=ol%C3%A1+mundo&vazio&x=a%3Db HTTP/1.1\r\nHost: s9\r\nX-Test: Sim\r\n\r\n")
    assertEquals("GET", req.method)
    assertEquals("/api/events", req.path)
    assertEquals("10", req.query["limit"])
    assertEquals("olá mundo", req.query["q"])
    assertEquals("", req.query["vazio"])
    assertEquals("a=b", req.query["x"])
    assertEquals("s9", req.header("host"))
    assertEquals("Sim", req.header("X-TEST"))
    assertEquals("192.168.1.9", req.remoteAddress)
    assertTrue(req.body.isEmpty())
  }

  @Test
  fun `faz parse de POST com corpo binario e cookies`() {
    val body = "{\"pin\":\"4821\",\"nome\":\"João\"}"
    val req = parse(
      "POST /api/login HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n" +
        "Cookie: a=1; baba_session=abc123; theme=dark\r\n\r\n$body",
    )
    assertEquals("POST", req.method)
    assertEquals(body, req.bodyText())
    assertEquals("abc123", req.cookie("baba_session"))
    assertEquals("dark", req.cookie("theme"))
    assertNull(req.cookie("inexistente"))
    assertNull(req.cookie("missing"))
  }

  @Test
  fun `combina cabecalhos cookie repetidos`() {
    val req = parse("GET / HTTP/1.1\r\nCookie: a=1\r\nCookie: baba_session=xyz\r\n\r\n")
    assertEquals("1", req.cookie("a"))
    assertEquals("xyz", req.cookie("baba_session"))
  }

  @Test
  fun `aceita corpo vazio e maiusculas no metodo`() {
    val req = parse("get /healthz HTTP/1.1\r\n\r\n")
    assertEquals("GET", req.method)
    assertEquals("/healthz", req.path)
  }

  @Test
  fun `rejeita requisicao malformada`() {
    assertThrows(HttpParseException::class.java) { parse("") }
    assertThrows(HttpParseException::class.java) { parse("GET /apenas-uma-coisa\r\n\r\n") }
    assertThrows(HttpParseException::class.java) { parse("GET / HTTP/1.1\r\nsem-dois-pontos\r\n\r\n") }
    assertThrows(HttpParseException::class.java) { parse("GET / HTTP/1.1\r\nContent-Length: abc\r\n\r\n") }
    assertThrows(HttpParseException::class.java) { parse("GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n") }
    assertThrows(HttpParseException::class.java) { parse("GET / HTTP/1.1\r\nContent-Length: 999999\r\n\r\n") }
    assertThrows(HttpParseException::class.java) { parse("GET / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n") }
  }

  @Test
  fun `rejeita corpo truncado`() {
    assertThrows(HttpParseException::class.java) {
      parse("POST /api/login HTTP/1.1\r\nContent-Length: 20\r\n\r\ncurto")
    }
  }

  @Test
  fun `resposta JSON define cabecalhos e corpo`() {
    val response = HttpResponse.json(200, jsonObject("ok" to true, "n" to null, "texto" to "olá \"mundo\""))
    assertEquals(200, response.status)
    assertEquals("application/json; charset=utf-8", response.header("Content-Type"))
    assertEquals("no-store", response.header("Cache-Control"))
    val json = JSONObject(response.bodyText())
    assertEquals(true, json.getBoolean("ok"))
    assertTrue(json.isNull("n"))
    assertEquals("olá \"mundo\"", json.getString("texto"))

    val withHeader = response.withHeader("Set-Cookie", "a=b").withHeader("X-Outro", "1")
    assertEquals("a=b", withHeader.header("set-cookie"))
    assertEquals("1", withHeader.header("X-Outro"))
    assertEquals(200, response.status)
  }

  @Test
  fun `serializa resposta HTTP com status cabecalhos e corpo`() {
    val out = ByteArrayOutputStream()
    writeHttpResponse(out, HttpResponse.text(201, "criado", headers = listOf("X-Test" to "ok")))
    val raw = out.toString(Charsets.UTF_8.name())
    assertTrue(raw.startsWith("HTTP/1.1 201 Created\r\n"))
    assertTrue(raw.contains("Content-Type: text/plain; charset=utf-8\r\n"))
    assertTrue(raw.contains("Content-Length: 6\r\n"))
    assertTrue(raw.contains("X-Test: ok\r\n"))
    assertTrue(raw.contains("Connection: close\r\n"))
    assertTrue(raw.endsWith("\r\n\r\ncriado"))
  }

  @Test
  fun `serializa corpo binario sem alterar bytes`() {
    val out = ByteArrayOutputStream()
    val bytes = byteArrayOf(0, 1, 2, 0x7F, 0x80.toByte())
    writeHttpResponse(out, HttpResponse.bytes(200, bytes, "image/jpeg"))
    val raw = out.toByteArray()
    val sep = "\r\n\r\n".toByteArray()
    val idx = (0..raw.size - sep.size).first { i -> sep.indices.all { raw[i + it] == sep[it] } }
    assertArrayEquals(bytes, raw.copyOfRange(idx + sep.size, raw.size))
  }

  @Test
  fun `helper JSON preserva nulos listas e escapa textos`() {
    val obj = jsonObject(
      "a" to 1,
      "b" to null,
      "c" to jsonArray(listOf("x", null, 2.5, true)),
      "d" to jsonObject("k" to "v\n\"z\""),
    )
    val parsed = JSONObject(obj.toString())
    assertEquals(1, parsed.getInt("a"))
    assertTrue(parsed.isNull("b"))
    val arr = parsed.getJSONArray("c")
    assertEquals("x", arr.getString(0))
    assertTrue(arr.isNull(1))
    assertEquals(2.5, arr.getDouble(2), 0.001)
    assertEquals(true, arr.getBoolean(3))
    assertEquals("v\n\"z\"", parsed.getJSONObject("d").getString("k"))
    assertEquals("\"olá\"", jsonText("olá"))
    assertEquals("null", jsonText(null))
  }
}
