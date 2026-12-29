package br.com.babaeletronica.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthTest {
  @Test
  fun `login com PIN correto cria sessao valida`() {
    var now = 1_000L
    val auth = AuthManager(pinProvider = { "4821" }, sessionTtlMs = 1_000, clock = { now })
    assertNull(auth.login("0000"))
    val token = auth.login("4821")
    assertNotNull(token)
    assertTrue(auth.isValid(token))
    assertFalse(auth.isValid("outro-token"))
    assertFalse(auth.isValid(null))
    now = 1_999L
    assertTrue(auth.isValid(token))
    now = 2_000L
    assertFalse(auth.isValid(token))
  }

  @Test
  fun `sessoes sao unicas e revogaveis`() {
    val auth = AuthManager(pinProvider = { "1234" })
    val a = auth.login("1234")!!
    val b = auth.login("1234")!!
    assertNotEquals(a, b)
    assertTrue(a.length >= 32)
    auth.revoke(a)
    assertFalse(auth.isValid(a))
    assertTrue(auth.isValid(b))
    auth.revokeAll()
    assertFalse(auth.isValid(b))
  }

  @Test
  fun `sem pin configurado ninguem entra`() {
    val auth = AuthManager(pinProvider = { null })
    assertNull(auth.login("1234"))
    assertNull(auth.login(""))
  }

  @Test
  fun `novo pin muda a comparacao`() {
    var pin = "1111"
    val auth = AuthManager(pinProvider = { pin })
    assertNull(auth.login("2222"))
    pin = "2222"
    assertNull(auth.login("1111"))
    assertNotNull(auth.login("2222"))
  }

  @Test
  fun `cookie de sessao tem atributos de seguranca`() {
    val cookie = Cookies.sessionCookie("abc", maxAgeSeconds = 3600)
    assertTrue(cookie.startsWith("baba_session=abc;"))
    assertTrue(cookie.contains("Path=/"))
    assertTrue(cookie.contains("HttpOnly"))
    assertTrue(cookie.contains("SameSite=Lax"))
    assertTrue(cookie.contains("Max-Age=3600"))
    val expired = Cookies.sessionCookie("", maxAgeSeconds = 0)
    assertTrue(expired.contains("Max-Age=0"))
  }

  @Test
  fun `throttle bloqueia apos tentativas e libera com o tempo`() {
    val throttle = LoginThrottle(maxAttempts = 3, windowMs = 1_000)
    assertFalse(throttle.isBlocked("a", 0))
    throttle.recordFailure("a", 0)
    throttle.recordFailure("a", 100)
    throttle.recordFailure("a", 200)
    assertTrue(throttle.isBlocked("a", 300))
    assertEquals(1L, throttle.retryAfterSeconds("a", 300))
    assertFalse(throttle.isBlocked("b", 300))
    assertTrue(throttle.isBlocked("a", 999))
    assertFalse(throttle.isBlocked("a", 1_000))
    throttle.recordSuccess("a")
    assertFalse(throttle.isBlocked("a", 1_000))
  }

  @Test
  fun `throttle ignora falhas antigas fora da janela`() {
    val throttle = LoginThrottle(maxAttempts = 2, windowMs = 500)
    throttle.recordFailure("ip", 0)
    throttle.recordFailure("ip", 100)
    assertTrue(throttle.isBlocked("ip", 300))
    assertFalse(throttle.isBlocked("ip", 501))
    throttle.recordFailure("ip", 450)
    assertTrue(throttle.isBlocked("ip", 451))
    assertFalse(throttle.isBlocked("ip", 650))
    assertFalse(throttle.isBlocked("ip", 950))
  }
}
