package be.knops.lumos.data

import android.content.Context
import android.util.Log
import be.knops.lumos.core.Embeddings
import be.knops.lumos.core.LampRefs
import be.knops.lumos.ha.HaStatus
import be.knops.lumos.ha.Lamp
import be.knops.lumos.ha.LumosApi
import be.knops.lumos.ha.LumosJson
import be.knops.lumos.ha.Registry
import be.knops.lumos.ha.Room
import be.knops.lumos.ha.str
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Local copy of the lamp registry from Home Assistant, saved to a file so matching works while the
 * connection is down. Also keeps the last room of this phone.
 */
class RegistryCache(
    context: Context,
    private val api: LumosApi,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val haStatus: StateFlow<HaStatus>,
) {
  private val file = File(context.filesDir, "registry.json")
  private val _lamps = MutableStateFlow<List<Lamp>>(emptyList())
  val lamps: StateFlow<List<Lamp>> = _lamps
  private var rev: Int? = null

  private val _room = MutableStateFlow<Room?>(null)
  val room: StateFlow<Room?> = _room
  private var roomAt = 0L

  /** Decoded embeddings per model id, rebuilt when the lamps change. */
  @Volatile private var refsCache: Pair<List<Lamp>, Map<String, List<LampRefs>>>? = null

  fun start() {
    scope.launch(Dispatchers.IO) { loadFile() }
    // Each (re)connect: register this device, sync, subscribe.
    scope.launch { connectedChanges { onConnected() } }
  }

  private suspend fun connectedChanges(block: suspend () -> Unit) {
    var wasConnected = false
    haStatus.collect { s ->
      val connected = s is HaStatus.Connected
      if (connected && !wasConnected) runCatching { block() }.onFailure { Log.w("Lumos", "sync: ${it.message}") }
      wasConnected = connected
    }
  }

  private suspend fun onConnected() {
    api.setDevice(settings.deviceId, settings.deviceName, settings.roomEntity)
    sync()
    // HaConnection restores the subscription after a reconnect, so subscribe only once
    if (!subscribed) {
      subscribed = true
      api.subscribe(settings.deviceId) { event -> onEvent(event) }
    }
  }

  private var subscribed = false

  private fun onEvent(event: JsonObject) {
    when (event.str("type")) {
      "registry" -> {
        val newRev = event["rev"]?.jsonPrimitive?.doubleOrNull?.toInt()
        if (newRev != rev) scope.launch { runCatching { sync() } }
      }
      "room" -> {
        _room.value =
            Room(
                roomEntity = event.str("room_entity"),
                areaId = event.str("area_id"),
                areaName = event.str("area_name"),
                ageS = event["age_s"]?.jsonPrimitive?.doubleOrNull,
                fresh = event["fresh"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        roomAt = System.currentTimeMillis()
      }
    }
  }

  suspend fun sync() {
    val reg = api.registry(sinceRev = rev)
    if (reg.unchanged) return
    apply(reg)
    withContext(Dispatchers.IO) { file.writeText(LumosJson.encodeToString(Registry.serializer(), reg)) }
  }

  private fun apply(reg: Registry) {
    rev = reg.rev
    _lamps.value = reg.lamps.orEmpty()
  }

  private fun loadFile() {
    if (!file.exists() || _lamps.value.isNotEmpty()) return
    runCatching { apply(LumosJson.decodeFromString(Registry.serializer(), file.readText())) }
  }

  /** The room to filter on, or null when it is unknown or old. Asks HA when the pushed value is old. */
  suspend fun freshRoom(maxAgeMs: Long = 10_000): String? {
    val pushed = _room.value
    if (pushed != null && System.currentTimeMillis() - roomAt < maxAgeMs) return pushed.areaId.takeIf { pushed.fresh }
    return runCatching { api.room(settings.deviceId) }
        .getOrNull()
        ?.also {
          _room.value = it
          roomAt = System.currentTimeMillis()
        }
        ?.let { if (it.fresh) it.areaId else null }
  }

  fun lampRefs(modelId: String): List<LampRefs> {
    val current = _lamps.value
    val cached = refsCache
    if (cached != null && cached.first === current) cached.second[modelId]?.let { return it }
    val byModel =
        current
            .flatMap { lamp -> lamp.references.map { it.modelId } }
            .distinct()
            .associateWith { model ->
              current.map { lamp ->
                val refs = lamp.references.filter { it.modelId == model }
                LampRefs(
                    lampId = lamp.id,
                    name = lamp.name,
                    areaId = lamp.areaId,
                    on = refs.filter { it.state == "on" }.map { Embeddings.decode(it.embedding) },
                    off = refs.filter { it.state == "off" }.map { Embeddings.decode(it.embedding) },
                )
              }
            }
    refsCache = current to byModel
    return byModel[modelId].orEmpty()
  }
}
