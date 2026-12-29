package br.com.babaeletronica.monitor

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

class HttpParseException(message: String) : Exception(message)

data class HttpRequest(
  val method: String,
  val path: String,
  val query: Map<String, String>,
  val headers: Map<String, String>,
  val body: ByteArray,
  val remoteAddress: String,
) {
  fun header(name: String): String? = headers[name.lowercase()]

  fun cookie(name: String): String? {
    val header = header("cookie") ?: return null
    for (part in header.split(';')) {
      val idx = part.indexOf('=')
      if (idx <= 0) continue
      if (part.substring(0, idx).trim() == name) return part.substring(idx + 1).trim()
    }
    return null
  }

  fun bodyText(): String = body.toString(Charsets.UTF_8)
}

object HttpParser {
  const val MAX_BODY_BYTES = 64 * 1024
  private const val MAX_LINE_BYTES = 8 * 1024
  private const val MAX_HEADERS = 100

  fun parse(input: InputStream, remoteAddress: String = ""): HttpRequest {
    val requestLine = readLine(input) ?: throw HttpParseException("Requisição vazia.")
    val parts = requestLine.split(' ')
    if (parts.size != 3) throw HttpParseException("Linha de requisição inválida.")
    val method = parts[0].uppercase()
    if (!method.matches(Regex("[A-Z]+"))) throw HttpParseException("Método inválido.")
    val target = parts[1]
    if (!parts[2].startsWith("HTTP/1.")) throw HttpParseException("Versão HTTP não suportada.")
    if (target.length > 4096) throw HttpParseException("URL longa demais.")

    val headers = LinkedHashMap<String, String>()
    var headerCount = 0
    while (true) {
      val line = readLine(input) ?: throw HttpParseException("Cabeçalhos incompletos.")
      if (line.isEmpty()) break
      if (++headerCount > MAX_HEADERS) throw HttpParseException("Cabeçalhos demais.")
      val colon = line.indexOf(':')
      if (colon <= 0) throw HttpParseException("Cabeçalho inválido.")
      val name = line.substring(0, colon).trim().lowercase()
      val value = line.substring(colon + 1).trim()
      val existing = headers[name]
      headers[name] = when {
        existing == null -> value
        name == "cookie" -> "$existing; $value"
        else -> "$existing, $value"
      }
    }

    val transferEncoding = headers["transfer-encoding"]
    if (transferEncoding != null && !transferEncoding.equals("identity", ignoreCase = true)) {
      throw HttpParseException("Transfer-Encoding não suportado.")
    }
    val contentLength = headers["content-length"]?.let { raw ->
      raw.toIntOrNull() ?: throw HttpParseException("Content-Length inválido.")
    } ?: 0
    if (contentLength < 0 || contentLength > MAX_BODY_BYTES) throw HttpParseException("Corpo grande demais.")

    val body = ByteArray(contentLength)
    var read = 0
    while (read < contentLength) {
      val n = input.read(body, read, contentLength - read)
      if (n < 0) throw HttpParseException("Corpo truncado.")
      read += n
    }

    val q = target.indexOf('?')
    val rawPath = if (q >= 0) target.substring(0, q) else target
    val rawQuery = if (q >= 0) target.substring(q + 1) else ""
    return HttpRequest(
      method = method,
      path = rawPath.ifEmpty { "/" },
      query = parseQuery(rawQuery),
      headers = headers,
      body = body,
      remoteAddress = remoteAddress,
    )
  }

  private fun parseQuery(raw: String): Map<String, String> {
    if (raw.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (pair in raw.split('&')) {
      if (pair.isEmpty()) continue
      val eq = pair.indexOf('=')
      val key = if (eq >= 0) pair.substring(0, eq) else pair
      val value = if (eq >= 0) pair.substring(eq + 1) else ""
      result[decode(key)] = decode(value)
    }
    return result
  }

  private fun decode(value: String): String = try {
    URLDecoder.decode(value, "UTF-8")
  } catch (_: IllegalArgumentException) {
    value
  }

  private fun readLine(input: InputStream): String? {
    val buffer = StringBuilder()
    var sawAny = false
    while (true) {
      val b = input.read()
      if (b < 0) {
        if (!sawAny) return null
        break
      }
      sawAny = true
      if (b == '\n'.code) break
      if (buffer.length >= MAX_LINE_BYTES) throw HttpParseException("Linha longa demais.")
      buffer.append(b.toChar())
    }
    if (buffer.isNotEmpty() && buffer[buffer.length - 1] == '\r') buffer.setLength(buffer.length - 1)
    return buffer.toString()
  }
}

data class HttpResponse(
  val status: Int,
  val headers: List<Pair<String, String>> = emptyList(),
  val body: ByteArray = ByteArray(0),
) {
  fun withHeader(name: String, value: String): HttpResponse = copy(headers = headers + (name to value))

  fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

  fun bodyText(): String = body.toString(Charsets.UTF_8)

  companion object {
    fun json(status: Int, value: Any?, headers: List<Pair<String, String>> = emptyList()): HttpResponse =
      HttpResponse(
        status = status,
        headers = listOf(
          "Content-Type" to "application/json; charset=utf-8",
          "Cache-Control" to "no-store",
        ) + headers,
        body = jsonText(value).toByteArray(Charsets.UTF_8),
      )

    fun text(
      status: Int,
      text: String,
      contentType: String = "text/plain; charset=utf-8",
      headers: List<Pair<String, String>> = emptyList(),
    ): HttpResponse = HttpResponse(status, listOf("Content-Type" to contentType) + headers, text.toByteArray(Charsets.UTF_8))

    fun html(status: Int, html: String, headers: List<Pair<String, String>> = emptyList()): HttpResponse =
      text(status, html, "text/html; charset=utf-8", headers)

    fun bytes(
      status: Int,
      bytes: ByteArray,
      contentType: String,
      headers: List<Pair<String, String>> = emptyList(),
    ): HttpResponse = HttpResponse(status, listOf("Content-Type" to contentType) + headers, bytes)

    fun empty(status: Int, headers: List<Pair<String, String>> = emptyList()): HttpResponse = HttpResponse(status, headers)
  }
}

fun reasonPhrase(status: Int): String = when (status) {
  200 -> "OK"
  201 -> "Created"
  204 -> "No Content"
  400 -> "Bad Request"
  401 -> "Unauthorized"
  403 -> "Forbidden"
  404 -> "Not Found"
  405 -> "Method Not Allowed"
  409 -> "Conflict"
  413 -> "Payload Too Large"
  429 -> "Too Many Requests"
  500 -> "Internal Server Error"
  503 -> "Service Unavailable"
  else -> "Status"
}

/** Escreve uma resposta HTTP/1.1 completa com Connection: close. */
fun writeHttpResponse(output: OutputStream, response: HttpResponse, includeBody: Boolean = true) {
  val builder = StringBuilder()
  builder.append("HTTP/1.1 ").append(response.status).append(' ').append(reasonPhrase(response.status)).append("\r\n")
  var hasContentLength = false
  var hasConnection = false
  for ((name, value) in response.headers) {
    if (name.equals("Content-Length", ignoreCase = true)) hasContentLength = true
    if (name.equals("Connection", ignoreCase = true)) hasConnection = true
    builder.append(name).append(": ").append(value).append("\r\n")
  }
  if (!hasContentLength) builder.append("Content-Length: ").append(response.body.size).append("\r\n")
  if (!hasConnection) builder.append("Connection: close\r\n")
  builder.append("\r\n")
  output.write(builder.toString().toByteArray(Charsets.ISO_8859_1))
  if (includeBody && response.body.isNotEmpty()) output.write(response.body)
  output.flush()
}
