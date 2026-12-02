package be.knops.lumos.ha

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One authenticated Home Assistant WebSocket connection. */
class HaSocket private constructor(val baseUrl: String) {
  private lateinit var ws: WebSocket
  private val nextId = AtomicInteger(1)
  private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement?>>()
  private val subscribers = ConcurrentHashMap<Int, (JsonObject) -> Unit>()
  private val authed = CompletableDeferred<Unit>()
  val closed = CompletableDeferred<Throwable?>()

  companion object {
    suspend fun open(http: OkHttpClient, baseUrl: String, token: String, timeoutMs: Long): HaSocket {
      val socket = HaSocket(baseUrl)
      val wsUrl = baseUrl.replaceFirst(Regex("^http"), "ws") + "/api/websocket"
      socket.ws = http.newWebSocket(Request.Builder().url(wsUrl).build(), socket.Listener(token))
      try {
        withTimeout(timeoutMs) { socket.authed.await() }
      } catch (e: Throwable) {
        socket.close()
        throw e
      }
      return socket
    }
  }

  suspend fun call(type: String, data: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 15_000): JsonElement? {
    val id = nextId.getAndIncrement()
    val deferred = CompletableDeferred<JsonElement?>()
    pending[id] = deferred
    send(id, type, data)
    return try {
      withTimeout(timeoutMs) { deferred.await() }
    } finally {
      pending.remove(id)
    }
  }

  /** Start a subscription. Events go to [onEvent]. Returns the subscription id. */
  suspend fun subscribe(type: String, data: JsonObject, onEvent: (JsonObject) -> Unit): Int {
    val id = nextId.getAndIncrement()
    subscribers[id] = onEvent
    val deferred = CompletableDeferred<JsonElement?>()
    pending[id] = deferred
    send(id, type, data)
    try {
      withTimeout(15_000) { deferred.await() }
    } catch (e: Throwable) {
      subscribers.remove(id)
      throw e
    } finally {
      pending.remove(id)
    }
    return id
  }

  fun close() {
    runCatching { ws.close(1000, null) }
    fail(null)
  }

  private fun send(id: Int, type: String, data: JsonObject) {
    val msg = buildJsonObject {
      put("id", id)
      put("type", type)
      data.forEach { (k, v) -> put(k, v) }
    }
    if (!ws.send(msg.toString())) throw HaException("not_connected", "WebSocket is closed")
  }

  private fun fail(error: Throwable?) {
    val e = error ?: HaException("not_connected", "Connection closed")
    pending.values.forEach { it.completeExceptionally(e) }
    pending.clear()
    if (!authed.isCompleted) authed.completeExceptionally(e)
    closed.complete(error)
  }

  private inner class Listener(private val token: String) : WebSocketListener() {
    override fun onMessage(webSocket: WebSocket, text: String) {
      val msg = runCatching { LumosJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
      when (msg["type"]?.jsonPrimitive?.contentOrNull) {
        "auth_required" ->
            webSocket.send(buildJsonObject { put("type", "auth"); put("access_token", token) }.toString())
        "auth_ok" -> authed.complete(Unit)
        "auth_invalid" -> {
          authed.completeExceptionally(HaException("auth_invalid", msg["message"]?.jsonPrimitive?.contentOrNull ?: ""))
          webSocket.close(1000, null)
        }
        "result" -> {
          val id = msg["id"]?.jsonPrimitive?.intOrNull ?: return
          val deferred = pending[id] ?: return
          if (msg["success"]?.jsonPrimitive?.booleanOrNull == true) {
            deferred.complete(msg["result"])
          } else {
            val err = msg["error"]?.jsonObject
            deferred.completeExceptionally(
                HaException(
                    err?.get("code")?.jsonPrimitive?.contentOrNull ?: "error",
                    err?.get("message")?.jsonPrimitive?.contentOrNull ?: "",
                ),
            )
          }
        }
        "event" -> {
          val id = msg["id"]?.jsonPrimitive?.intOrNull ?: return
          val event = msg["event"] as? JsonObject ?: return
          subscribers[id]?.invoke(event)
        }
      }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t)

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail(null)
  }
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
