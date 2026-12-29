package br.com.babaeletronica.monitor

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor HTTP/1.1 enxuto em cima de ServerSocket, sem dependências externas.
 * Também serve o stream MJPEG e o WebSocket de áudio ao vivo.
 */
class MonitorServer(
  port: Int,
  private val api: MonitorApi,
  private val frames: FrameHub,
  private val audio: AudioBuffer,
  private val bindAddress: String = "0.0.0.0",
) {
  private val requestedPort = port
  private val running = AtomicBoolean(false)
  private val clients = ConcurrentHashMap.newKeySet<Socket>()

  @Volatile
  private var serverSocket: ServerSocket? = null

  @Volatile
  private var acceptThread: Thread? = null

  @Volatile
  private var executor: ExecutorService? = null

  val port: Int
    get() = serverSocket?.localPort ?: -1

  fun start() {
    check(running.compareAndSet(false, true)) { "O servidor já foi iniciado." }
    try {
      val socket = ServerSocket()
      socket.reuseAddress = true
      socket.bind(InetSocketAddress(bindAddress, requestedPort), BACKLOG)
      serverSocket = socket
      executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "baba-http-client").apply { isDaemon = true }
      }
      acceptThread = Thread({ acceptLoop(socket) }, "baba-http-accept").apply {
        isDaemon = true
        start()
      }
    } catch (e: Exception) {
      running.set(false)
      closeQuietly(serverSocket)
      throw e
    }
  }

  fun stop() {
    if (!running.compareAndSet(true, false)) return
    closeQuietly(serverSocket)
    frames.close()
    audio.close()
    clients.forEach { closeQuietly(it) }
    clients.clear()
    executor?.shutdownNow()
    runCatching { acceptThread?.join(1_000) }
  }

  private fun acceptLoop(socket: ServerSocket) {
    while (running.get()) {
      val client = try {
        socket.accept()
      } catch (_: IOException) {
        if (running.get()) continue else break
      }
      clients.add(client)
      val pool = executor
      if (pool == null || pool.isShutdown) {
        closeQuietly(client)
        clients.remove(client)
        continue
      }
      try {
        pool.execute { handleClient(client) }
      } catch (_: RejectedExecutionException) {
        closeQuietly(client)
        clients.remove(client)
      }
    }
  }

  private fun handleClient(socket: Socket) {
    try {
      socket.tcpNoDelay = true
      socket.soTimeout = REQUEST_TIMEOUT_MS
      val input = BufferedInputStream(socket.getInputStream())
      val output = BufferedOutputStream(socket.getOutputStream())
      val remote = socket.inetAddress?.hostAddress ?: ""
      val request = try {
        HttpParser.parse(input, remote)
      } catch (_: HttpParseException) {
        writeHttpResponse(output, api.errorResponse(400, "Requisição inválida."))
        return
      }
      when (request.path) {
        "/stream.mjpg" -> handleMjpeg(socket, output, request)
        "/ws/audio" -> handleAudioSocket(socket, output, request)
        else -> writeHttpResponse(output, api.handle(request))
      }
    } catch (_: IOException) {
      // O navegador fechou a conexão (comum em MJPEG/WebSocket). Nada a fazer.
    } catch (e: Exception) {
      System.err.println("baba-http: ${e.javaClass.simpleName}: ${e.message}")
      try {
        if (!socket.isClosed) {
          writeHttpResponse(BufferedOutputStream(socket.getOutputStream()), api.errorResponse(500, "Erro interno."))
        }
      } catch (_: IOException) {
        // conexão já encerrada
      }
    } finally {
      clients.remove(socket)
      closeQuietly(socket)
    }
  }

  private fun handleMjpeg(socket: Socket, output: BufferedOutputStream, request: HttpRequest) {
    if (request.method != "GET") {
      writeHttpResponse(output, api.errorResponse(405, "Método não permitido.", listOf("Allow" to "GET")))
      return
    }
    if (!api.isAuthenticated(request)) {
      writeHttpResponse(output, api.errorResponse(401, "Sessão expirada. Entre com o PIN."))
      return
    }
    val head = "HTTP/1.1 200 OK\r\n" +
      "Content-Type: multipart/x-mixed-replace; boundary=$MJPEG_BOUNDARY\r\n" +
      "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
      "Pragma: no-cache\r\n" +
      "Connection: close\r\n" +
      "X-Content-Type-Options: nosniff\r\n" +
      "Referrer-Policy: no-referrer\r\n" +
      "\r\n"
    output.write(head.toByteArray(Charsets.ISO_8859_1))
    output.flush()

    var lastSequence = 0L
    while (running.get() && !socket.isClosed) {
      val frame = frames.awaitFrame(lastSequence, FRAME_WAIT_MS)
      if (frame == null) {
        if (!running.get()) break
        continue
      }
      lastSequence = frame.sequence
      val partHead = "--$MJPEG_BOUNDARY\r\n" +
        "Content-Type: image/jpeg\r\n" +
        "Content-Length: ${frame.jpeg.size}\r\n" +
        "X-Frame-Id: ${frame.sequence}\r\n" +
        "\r\n"
      output.write(partHead.toByteArray(Charsets.ISO_8859_1))
      output.write(frame.jpeg)
      output.write(CRLF)
      output.flush()
    }
  }

  private fun handleAudioSocket(socket: Socket, output: BufferedOutputStream, request: HttpRequest) {
    val upgrade = request.header("upgrade")
    val key = request.header("sec-websocket-key")
    if (request.method != "GET" || !upgrade.equals("websocket", ignoreCase = true) || key.isNullOrBlank()) {
      writeHttpResponse(output, api.errorResponse(400, "Handshake WebSocket inválido."))
      return
    }
    if (!api.isAuthenticated(request)) {
      writeHttpResponse(output, api.errorResponse(401, "Sessão expirada. Entre com o PIN."))
      return
    }
    val handshake = "HTTP/1.1 101 Switching Protocols\r\n" +
      "Upgrade: websocket\r\n" +
      "Connection: Upgrade\r\n" +
      "Sec-WebSocket-Accept: ${WebSocket.acceptKey(key)}\r\n" +
      "\r\n"
    output.write(handshake.toByteArray(Charsets.ISO_8859_1))
    output.flush()

    var offset = maxOf(0L, audio.latestOffset() - JITTER_BYTES)
    while (running.get() && !socket.isClosed) {
      val end = audio.waitForData(offset, PING_INTERVAL_MS)
      if (end < 0 || !running.get()) break
      if (end <= offset) {
        output.write(WebSocket.pingFrame())
        output.flush()
        continue
      }
      val chunk = audio.readFrom(offset, MAX_WS_CHUNK) ?: break
      output.write(WebSocket.binaryFrame(chunk.data))
      output.flush()
      offset = chunk.nextOffset
    }
  }

  private fun closeQuietly(closeable: java.io.Closeable?) {
    runCatching { closeable?.close() }
  }

  companion object {
    private const val BACKLOG = 32
    private const val REQUEST_TIMEOUT_MS = 15_000
    private const val FRAME_WAIT_MS = 15_000L
    private const val PING_INTERVAL_MS = 15_000L
    private const val JITTER_BYTES = 3_200L
    private const val MAX_WS_CHUNK = 4_096
    private const val MJPEG_BOUNDARY = "babaFrame"
    private val CRLF = "\r\n".toByteArray(Charsets.ISO_8859_1)
  }
}
