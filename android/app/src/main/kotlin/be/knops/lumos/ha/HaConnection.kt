package be.knops.lumos.ha

import android.util.Log
import be.knops.lumos.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

sealed interface HaStatus {
  data object NeedsLogin : HaStatus

  data object Connecting : HaStatus

  data class Connected(val url: String) : HaStatus

  data class Failed(val message: String) : HaStatus
}

/**
 * Keeps one WebSocket to Home Assistant open. Tries the local URL first (short timeout), then the
 * remote URL. Reconnects with back-off and restores subscriptions.
 */
class HaConnection(
    private val http: OkHttpClient,
    private val settings: Settings,
    private val auth: HaAuth,
    private val scope: CoroutineScope,
) {
  private val _status = MutableStateFlow<HaStatus>(HaStatus.Connecting)
  val status: StateFlow<HaStatus> = _status

  @Volatile private var socket: HaSocket? = null
  private val subscriptions = mutableListOf<Triple<String, JsonObject, (JsonObject) -> Unit>>()
  private var loop: Job? = null

  fun start() {
    if (loop?.isActive == true) return
    loop = scope.launch { run() }
    // Reconnect at once when URLs or login change
    scope.launch {
      var last = settings.urls to settings.loggedIn
      settings.version.collect {
        val now = settings.urls to settings.loggedIn
        if (now != last) {
          last = now
          socket?.close()
        }
      }
    }
  }

  fun reconnect() {
    socket?.close()
  }

  private suspend fun run() {
    var backoff = 1_000L
    while (scope.isActive) {
      if (!settings.loggedIn || settings.urls.isEmpty()) {
        _status.value = HaStatus.NeedsLogin
        settings.version.first { settings.loggedIn && settings.urls.isNotEmpty() }
        continue
      }
      _status.value = HaStatus.Connecting
      var connected = false
      for ((i, url) in settings.urls.withIndex()) {
        val isLocal = url == settings.localUrl && settings.urls.size > 1 && i == 0
        try {
          val token = auth.accessToken()
          val s = HaSocket.open(http, url, token, if (isLocal) 2_500 else 10_000)
          socket = s
          resubscribe(s)
          _status.value = HaStatus.Connected(url)
          connected = true
          backoff = 1_000L
          s.closed.await()
          socket = null
          break
        } catch (e: HaException) {
          Log.w("Lumos", "HA $url: ${e.message}")
          if (e.code == "auth_invalid") settings.accessToken = null
          _status.value = HaStatus.Failed(e.message ?: e.code)
        } catch (e: Exception) {
          Log.w("Lumos", "HA $url: ${e.message}")
          _status.value = HaStatus.Failed(e.message ?: e.javaClass.simpleName)
        }
      }
      if (!connected) {
        delay(backoff)
        backoff = (backoff * 2).coerceAtMost(30_000L)
      }
    }
  }

  private suspend fun resubscribe(s: HaSocket) {
    val subs = synchronized(subscriptions) { subscriptions.toList() }
    for ((type, data, handler) in subs) runCatching { s.subscribe(type, data, handler) }
  }

  suspend fun call(type: String, data: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 15_000): JsonElement? {
    val s = socket ?: throw HaException("not_connected", "Not connected to Home Assistant")
    return s.call(type, data, timeoutMs)
  }

  /** Subscribe now (if connected) and again after each reconnect. */
  suspend fun subscribe(type: String, data: JsonObject, onEvent: (JsonObject) -> Unit) {
    synchronized(subscriptions) {
      subscriptions.removeAll { it.first == type }
      subscriptions += Triple(type, data, onEvent)
    }
    socket?.let { runCatching { it.subscribe(type, data, onEvent) } }
  }

  /** Drop the subscription of this type and open it again with new data (for example a new device id). */
  fun resubscribeAll() = reconnect()
}
