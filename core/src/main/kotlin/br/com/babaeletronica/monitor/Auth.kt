package br.com.babaeletronica.monitor

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

class AuthManager(
  private val pinProvider: () -> String?,
  private val sessionTtlMs: Long = DEFAULT_TTL_MS,
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val random: SecureRandom = SecureRandom(),
) {
  private val sessions = ConcurrentHashMap<String, Long>()

  fun login(pin: String): String? {
    val expected = pinProvider() ?: return null
    if (!constantTimeEquals(expected, pin)) return null
    return createSession()
  }

  fun createSession(): String {
    val bytes = ByteArray(32)
    random.nextBytes(bytes)
    val token = bytes.joinToString("") { "%02x".format(it) }
    sessions[token] = clock() + sessionTtlMs
    return token
  }

  fun isValid(token: String?): Boolean {
    if (token.isNullOrEmpty()) return false
    val expiresAt = sessions[token] ?: return false
    if (clock() >= expiresAt) {
      sessions.remove(token)
      return false
    }
    return true
  }

  fun revoke(token: String?) {
    if (token != null) sessions.remove(token)
  }

  fun revokeAll() {
    sessions.clear()
  }

  private fun constantTimeEquals(a: String, b: String): Boolean {
    val left = a.toByteArray(Charsets.UTF_8)
    val right = b.toByteArray(Charsets.UTF_8)
    var diff = left.size xor right.size
    val length = maxOf(left.size, right.size)
    for (i in 0 until length) {
      val x = if (i < left.size) left[i].toInt() else 0
      val y = if (i < right.size) right[i].toInt() else 0
      diff = diff or (x xor y)
    }
    return diff == 0
  }

  companion object {
    const val DEFAULT_TTL_MS = 30L * 24 * 60 * 60 * 1000
  }
}

object Cookies {
  const val SESSION = "baba_session"

  fun sessionCookie(value: String, maxAgeSeconds: Long): String =
    "$SESSION=$value; Path=/; HttpOnly; SameSite=Lax; Max-Age=$maxAgeSeconds"
}

class LoginThrottle(
  private val maxAttempts: Int = 5,
  private val windowMs: Long = 30_000,
) {
  private val failures = HashMap<String, ArrayDeque<Long>>()

  @Synchronized
  fun isBlocked(ip: String, nowMs: Long): Boolean = prune(ip, nowMs).size >= maxAttempts

  @Synchronized
  fun retryAfterSeconds(ip: String, nowMs: Long): Long {
    val queue = prune(ip, nowMs)
    if (queue.size < maxAttempts) return 0
    val unlockAt = queue.first() + windowMs
    val remaining = unlockAt - nowMs
    return if (remaining <= 0) 0 else ceil(remaining / 1000.0).toLong().coerceAtLeast(1)
  }

  @Synchronized
  fun recordFailure(ip: String, nowMs: Long) {
    val queue = prune(ip, nowMs)
    queue.addLast(nowMs)
  }

  @Synchronized
  fun recordSuccess(ip: String) {
    failures.remove(ip)
  }

  private fun prune(ip: String, nowMs: Long): ArrayDeque<Long> {
    val queue = failures.getOrPut(ip) { ArrayDeque() }
    while (queue.isNotEmpty() && nowMs - queue.first() >= windowMs) queue.removeFirst()
    return queue
  }
}
