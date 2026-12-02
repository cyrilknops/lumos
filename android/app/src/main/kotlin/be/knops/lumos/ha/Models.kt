package be.knops.lumos.ha

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

val LumosJson = Json {
  ignoreUnknownKeys = true
  explicitNulls = false
  encodeDefaults = true
}

class HaException(val code: String, message: String) : Exception("$code: $message")

@Serializable
data class Reference(
    val id: String,
    val state: String,
    @SerialName("model_id") val modelId: String,
    val dims: Int,
    val embedding: String,
    val thumb: String? = null,
)

@Serializable
data class Lamp(
    val id: String,
    @SerialName("entity_id") val entityId: String,
    val name: String,
    @SerialName("area_id") val areaId: String? = null,
    val references: List<Reference> = emptyList(),
)

@Serializable
data class Registry(val rev: Int, val unchanged: Boolean = false, val lamps: List<Lamp>? = null)

@Serializable
data class Room(
    @SerialName("room_entity") val roomEntity: String? = null,
    @SerialName("area_id") val areaId: String? = null,
    @SerialName("area_name") val areaName: String? = null,
    @SerialName("age_s") val ageS: Double? = null,
    val fresh: Boolean = false,
)

@Serializable
data class RoomEntity(
    @SerialName("entity_id") val entityId: String,
    val name: String,
    val state: String? = null,
    @SerialName("area_id") val areaId: String? = null,
)

@Serializable
data class CommandResult(
    val ok: Boolean,
    val reason: String? = null,
    val name: String? = null,
    val state: String? = null,
    val threshold: Double? = null,
)

@Serializable
data class Info(val name: String, val rev: Int, val threshold: Double, @SerialName("room_max_age") val roomMaxAge: Double)

@Serializable
data class HaEntityState(
    @SerialName("entity_id") val entityId: String,
    val state: String,
    val attributes: JsonObject = JsonObject(emptyMap()),
) {
  val friendlyName: String
    get() = (attributes["friendly_name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: entityId
}

@Serializable
data class Tokens(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("token_type") val tokenType: String = "Bearer",
)
