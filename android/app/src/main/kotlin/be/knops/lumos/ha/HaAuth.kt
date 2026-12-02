package be.knops.lumos.ha

import android.net.Uri
import be.knops.lumos.data.Settings
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Home Assistant login with the standard OAuth (IndieAuth) flow.
 *
 * The client id is a page that lists [REDIRECT_URI] in a `<link rel="redirect_uri">` tag
 * (docs/index.html in the repo, served by GitHub Pages). Home Assistant reads it to allow the
 * lumos:// redirect.
 */
class HaAuth(private val http: OkHttpClient, private val settings: Settings) {
  companion object {
    const val CLIENT_ID = "https://cyrilknops.github.io/lumos/"
    const val REDIRECT_URI = "lumos://auth-callback"
  }

  private val mutex = Mutex()
  private var pendingState: String? = null
  private var pendingBase: String? = null

  fun authorizeUri(baseUrl: String): Uri {
    val state = java.util.UUID.randomUUID().toString()
    pendingState = state
    pendingBase = baseUrl
    return Uri.parse("$baseUrl/auth/authorize")
        .buildUpon()
        .appendQueryParameter("client_id", CLIENT_ID)
        .appendQueryParameter("redirect_uri", REDIRECT_URI)
        .appendQueryParameter("state", state)
        .build()
  }

  /** Handle lumos://auth-callback?code=...&state=... */
  suspend fun handleCallback(uri: Uri) {
    val code = uri.getQueryParameter("code") ?: throw HaException("auth", "No code in callback")
    val state = uri.getQueryParameter("state")
    if (state == null || state != pendingState) throw HaException("auth", "State does not match")
    val base = pendingBase ?: throw HaException("auth", "No login in progress")
    val tokens =
        post(base, FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("client_id", CLIENT_ID).build())
    store(tokens)
    pendingState = null
  }

  /** A valid access token. Refreshes it when it expires within 60 s. */
  suspend fun accessToken(): String =
      mutex.withLock {
        val current = settings.accessToken
        if (current != null && System.currentTimeMillis() < settings.tokenExpiresAt - 60_000) return current
        val refresh = settings.refreshToken ?: throw HaException("auth", "Not logged in")
        var last: Exception? = null
        for (base in settings.urls) {
          try {
            val tokens =
                post(base, FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", CLIENT_ID).build())
            store(tokens)
            return tokens.accessToken
          } catch (e: HaException) {
            if (e.code == "invalid_grant") {
              settings.logout()
              throw e
            }
            last = e
          } catch (e: IOException) {
            last = e
          }
        }
        throw last ?: HaException("auth", "No Home Assistant URL configured")
      }

  private fun store(tokens: Tokens) {
    settings.accessToken = tokens.accessToken
    settings.tokenExpiresAt = System.currentTimeMillis() + tokens.expiresIn * 1000
    tokens.refreshToken?.let { settings.refreshToken = it }
  }

  private suspend fun post(base: String, body: FormBody): Tokens =
      withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$base/auth/token").post(body).build()
        http.newCall(req).execute().use { res ->
          val text = res.body?.string().orEmpty()
          if (!res.isSuccessful) {
            val code = Regex("\"error\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1) ?: "http_${res.code}"
            throw HaException(code, "Token request failed (${res.code})")
          }
          LumosJson.decodeFromString(Tokens.serializer(), text)
        }
      }
}
