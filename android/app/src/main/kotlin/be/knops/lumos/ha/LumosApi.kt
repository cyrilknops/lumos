package be.knops.lumos.ha

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Typed calls to the lumos WebSocket API of the HA integration, plus a few core HA calls. */
class LumosApi(private val ha: HaConnection) {

  private suspend fun <T> call(type: String, ser: KSerializer<T>, data: JsonObject = JsonObject(emptyMap())): T {
    val result: JsonElement = ha.call(type, data) ?: JsonNull
    return LumosJson.decodeFromJsonElement(ser, result)
  }

  suspend fun info(): Info = call("lumos/info", Info.serializer())

  suspend fun registry(sinceRev: Int? = null, includeThumbs: Boolean = false): Registry =
      call(
          "lumos/registry",
          Registry.serializer(),
          buildJsonObject {
            sinceRev?.let { put("since_rev", it) }
            put("include_thumbs", includeThumbs)
          },
      )

  suspend fun upsertLamp(entityId: String, name: String? = null, lampId: String? = null, areaId: String? = null): Lamp =
      call(
          "lumos/lamp/upsert",
          Lamp.serializer(),
          buildJsonObject {
            put("entity_id", entityId)
            name?.let { put("name", it) }
            lampId?.let { put("lamp_id", it) }
            areaId?.let { put("area_id", it) }
          },
      )

  suspend fun deleteLamp(lampId: String) {
    ha.call("lumos/lamp/delete", buildJsonObject { put("lamp_id", lampId) })
  }

  suspend fun addReference(lampId: String, state: String, modelId: String, embedding: String, thumb: String?) {
    ha.call(
        "lumos/reference/add",
        buildJsonObject {
          put("lamp_id", lampId)
          put("state", state)
          put("model_id", modelId)
          put("embedding", embedding)
          thumb?.let { put("thumb", it) }
        },
    )
  }

  suspend fun clearReferences(lampId: String) {
    ha.call("lumos/reference/clear", buildJsonObject { put("lamp_id", lampId) })
  }

  suspend fun roomEntities(): List<RoomEntity> {
    val result = ha.call("lumos/room_entities")?.jsonObject?.get("entities") ?: return emptyList()
    return LumosJson.decodeFromJsonElement(ListSerializer(RoomEntity.serializer()), result)
  }

  suspend fun setDevice(deviceId: String, name: String, roomEntity: String?) {
    ha.call(
        "lumos/device/set",
        buildJsonObject {
          put("device_id", deviceId)
          put("name", name)
          put("room_entity", roomEntity)
        },
    )
  }

  suspend fun room(deviceId: String): Room = call("lumos/room", Room.serializer(), buildJsonObject { put("device_id", deviceId) })

  suspend fun command(
      lampId: String,
      action: String,
      score: Float,
      margin: Float?,
      deviceId: String,
      transcript: String?,
  ): CommandResult =
      call(
          "lumos/command",
          CommandResult.serializer(),
          buildJsonObject {
            put("lamp_id", lampId)
            put("action", action)
            put("score", score.coerceIn(-1f, 1f).toDouble())
            margin?.let { put("margin", it.coerceIn(0f, 2f).toDouble()) }
            put("device_id", deviceId)
            transcript?.let { put("transcript", it.take(200)) }
          },
      )

  /** Registry and room changes. */
  suspend fun subscribe(deviceId: String, onEvent: (JsonObject) -> Unit) =
      ha.subscribe("lumos/subscribe", buildJsonObject { put("device_id", deviceId) }, onEvent)

  // Core Home Assistant ------------------------------------------------------

  /** Lights and switches that can be a lamp. KAON entities (must stay on) are left out. */
  suspend fun lights(): List<HaEntityState> {
    val all = ha.call("get_states") ?: return emptyList()
    return LumosJson.decodeFromJsonElement(ListSerializer(HaEntityState.serializer()), all)
        .filter { it.entityId.startsWith("light.") || it.entityId.startsWith("switch.") }
        .filterNot { it.friendlyName.trim().uppercase().startsWith("KAON") }
        .sortedWith(compareBy({ !it.entityId.startsWith("light.") }, { it.friendlyName.lowercase() }))
  }

  /** turn_on / turn_off / toggle on a light or a switch. */
  suspend fun light(entityId: String, service: String) {
    ha.call(
        "call_service",
        buildJsonObject {
          put("domain", entityId.substringBefore('.'))
          put("service", service)
          putJsonObject("target") { put("entity_id", entityId) }
        },
    )
  }
}
