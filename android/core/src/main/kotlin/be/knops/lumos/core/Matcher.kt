package be.knops.lumos.core

/** One taught lamp, with its reference embeddings for one model. */
data class LampRefs(
    val lampId: String,
    val name: String,
    val areaId: String?,
    val on: List<FloatArray>,
    val off: List<FloatArray>,
)

data class Score(val lampId: String, val name: String, val score: Float, val litState: String)

data class MatchConfig(
    /** Absolute minimum cosine score. */
    val threshold: Float = 0.78f,
    /** Best minus second best must be at least this. */
    val margin: Float = 0.06f,
    /** Extra margin when no fresh room is known. */
    val unknownRoomExtraMargin: Float = 0.04f,
)

sealed interface MatchResult {
  val ranked: List<Score>

  data class Match(val best: Score, val margin: Float, override val ranked: List<Score>) : MatchResult

  /** No lamp is good enough. reason: no_lamps, low_score, ambiguous */
  data class NoMatch(val reason: String, override val ranked: List<Score>) : MatchResult
}

object Matcher {

  /**
   * Score each frame embedding (for example full frame and centre crop) against all lamps.
   *
   * @param room the current HA area, or null when it is unknown or too old.
   */
  fun match(
      frames: List<FloatArray>,
      lamps: List<LampRefs>,
      room: String?,
      config: MatchConfig = MatchConfig(),
  ): MatchResult {
    val inRoom = if (room != null) lamps.filter { it.areaId == room } else lamps
    // A lamp without an area cannot be filtered: keep it, so a lamp with a missing area still works
    val candidates =
        (if (room != null) inRoom + lamps.filter { it.areaId == null } else inRoom).filter {
          it.on.isNotEmpty() || it.off.isNotEmpty()
        }
    if (candidates.isEmpty() || frames.isEmpty()) return MatchResult.NoMatch("no_lamps", emptyList())

    val ranked =
        candidates
            .map { lamp ->
              val sOn = best(frames, lamp.on)
              val sOff = best(frames, lamp.off)
              Score(lamp.lampId, lamp.name, maxOf(sOn, sOff), if (sOn >= sOff) "on" else "off")
            }
            .sortedByDescending { it.score }

    val best = ranked.first()
    if (best.score < config.threshold) return MatchResult.NoMatch("low_score", ranked)
    val margin = if (ranked.size > 1) best.score - ranked[1].score else 1f
    val needed = config.margin + if (room == null) config.unknownRoomExtraMargin else 0f
    if (ranked.size > 1 && margin < needed) return MatchResult.NoMatch("ambiguous", ranked)
    return MatchResult.Match(best, margin, ranked)
  }

  private fun best(frames: List<FloatArray>, refs: List<FloatArray>): Float {
    var best = -1f
    for (f in frames) for (r in refs) {
      if (f.size != r.size) continue
      val s = Embeddings.cosine(f, r)
      if (s > best) best = s
    }
    return best
  }

  /**
   * For the teach self-test: for each reference of a lamp, the best score against any other lamp in
   * the same area. A high value means the two lamps look alike.
   */
  fun closestOther(lamp: LampRefs, lamps: List<LampRefs>): Pair<LampRefs, Float>? =
      lamps
          .filter { it.lampId != lamp.lampId && (it.areaId == lamp.areaId || it.areaId == null || lamp.areaId == null) }
          .map { other -> other to best(lamp.on + lamp.off, other.on + other.off) }
          .maxByOrNull { it.second }
}
