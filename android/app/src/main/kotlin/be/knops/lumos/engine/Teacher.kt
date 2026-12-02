package be.knops.lumos.engine

import android.graphics.Bitmap
import be.knops.lumos.AppGraph
import be.knops.lumos.core.Embeddings
import be.knops.lumos.core.LampRefs
import be.knops.lumos.core.Matcher
import be.knops.lumos.ha.Lamp
import be.knops.lumos.vision.Embedder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TeachPhase { IDLE, ON, OFF, UPLOADING, DONE }

data class Shot(val bitmap: Bitmap, val state: String, val embedding: FloatArray, val thumb: String)

data class TeachState(
    val lamp: Lamp? = null,
    val phase: TeachPhase = TeachPhase.IDLE,
    val shots: List<Shot> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    /** Self-test: the most similar other lamp in the same room, and its score. */
    val closest: Pair<String, Float>? = null,
)

/**
 * Teach wizard: the app turns the lamp on through HA, you take 5–10 photos with the glasses, then
 * the same with the lamp off. Then the embeddings go to HA.
 */
class Teacher(private val g: AppGraph) {
  companion object {
    const val MIN_SHOTS = 3
    const val TARGET_SHOTS = 6
  }

  private val _state = MutableStateFlow(TeachState())
  val state: StateFlow<TeachState> = _state
  private val lock = Mutex()

  fun isCapturing() = _state.value.phase == TeachPhase.ON || _state.value.phase == TeachPhase.OFF

  suspend fun begin(lamp: Lamp, replace: Boolean) {
    _state.value = TeachState(lamp = lamp, phase = TeachPhase.ON, message = "Turning the lamp on…")
    runCatching {
      if (replace) g.api.clearReferences(lamp.id)
      g.api.light(lamp.entityId, "turn_on")
    }.onFailure { msg("Could not turn the lamp on: ${it.message}") }
    msg("Look at the lamp (on). Press the capture button $TARGET_SHOTS times, from different places.")
  }

  suspend fun capture() =
      lock.withLock {
        val st = _state.value
        if (!isCapturing() || st.busy) return@withLock
        _state.update { it.copy(busy = true) }
        val bitmap = g.glasses.capture()
        if (bitmap == null) {
          g.speaker.errorBeep()
          _state.update { it.copy(busy = false, message = "No photo. Are the glasses connected?") }
          return@withLock
        }
        val state = if (st.phase == TeachPhase.ON) "on" else "off"
        val shot = Shot(bitmap, state, g.embedder.embed(bitmap), g.embedder.thumbnail(bitmap))
        g.speaker.beep()
        _state.update { it.copy(busy = false, shots = it.shots + shot, message = "${it.shots.count { s -> s.state == state } + 1} photos ($state)") }
      }

  fun removeShot(shot: Shot) = _state.update { it.copy(shots = it.shots - shot) }

  suspend fun next() {
    val st = _state.value
    val lamp = st.lamp ?: return
    when (st.phase) {
      TeachPhase.ON -> {
        _state.update { it.copy(phase = TeachPhase.OFF, message = "Turning the lamp off…") }
        runCatching { g.api.light(lamp.entityId, "turn_off") }.onFailure { msg("Could not turn the lamp off: ${it.message}") }
        msg("Look at the lamp (off). Press the capture button $TARGET_SHOTS times.")
      }
      TeachPhase.OFF -> upload(lamp)
      else -> Unit
    }
  }

  private suspend fun upload(lamp: Lamp) {
    _state.update { it.copy(phase = TeachPhase.UPLOADING, message = "Saving to Home Assistant…") }
    try {
      for (shot in _state.value.shots) {
        g.api.addReference(lamp.id, shot.state, Embedder.MODEL_ID, Embeddings.encode(shot.embedding), shot.thumb)
      }
      g.registry.sync()
      val all = g.registry.lampRefs(Embedder.MODEL_ID)
      val mine = all.firstOrNull { it.lampId == lamp.id } ?: LampRefs(lamp.id, lamp.name, lamp.areaId, emptyList(), emptyList())
      val closest = Matcher.closestOther(mine, all)
      val warn =
          if (closest != null && closest.second > g.settings.threshold) {
            " Warning: it looks like ${closest.first.name} (${"%.2f".format(closest.second)}). The room filter must separate them."
          } else ""
      _state.update {
        it.copy(phase = TeachPhase.DONE, closest = closest?.let { c -> c.first.name to c.second }, message = "Saved ${it.shots.size} photos.$warn")
      }
    } catch (e: Exception) {
      _state.update { it.copy(phase = TeachPhase.OFF, message = "Saving failed: ${e.message}. Try again.") }
    }
  }

  fun cancel() {
    _state.value = TeachState()
  }

  private fun msg(m: String) = _state.update { it.copy(message = m) }

  fun canGoOn(): Boolean {
    val st = _state.value
    val state = if (st.phase == TeachPhase.ON) "on" else "off"
    return st.shots.count { it.state == state } >= MIN_SHOTS
  }
}
