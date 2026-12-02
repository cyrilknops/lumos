package be.knops.lumos.engine

import android.graphics.Bitmap
import android.util.Log
import be.knops.lumos.AppGraph
import be.knops.lumos.core.Action
import be.knops.lumos.core.Command
import be.knops.lumos.core.Grammar
import be.knops.lumos.core.Lang
import be.knops.lumos.core.MatchConfig
import be.knops.lumos.core.MatchResult
import be.knops.lumos.core.Matcher
import be.knops.lumos.data.SpeechSource
import be.knops.lumos.glasses.Press
import be.knops.lumos.vision.Embedder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** Press → photo + speech + room (in parallel) → match → command → spoken result. */
class CommandEngine(private val g: AppGraph) {
  private val busy = Mutex()

  /** [preset]: the action from the button (button-only mode); null = listen for a voice command. */
  suspend fun run(press: Press, preset: Action? = null) {
    if (!busy.tryLock()) return // One command at a time
    try {
      runLocked(press, preset)
    } finally {
      busy.unlock()
    }
  }

  private fun replyLang(): Lang = if (g.settings.phoneLanguage.startsWith("nl")) Lang.NL else Lang.EN

  /** Take a photo and log the score of each lamp. Switches nothing. */
  suspend fun testMatch() {
    if (!busy.tryLock()) return
    try {
      val t0 = System.currentTimeMillis()
      g.speaker.beep()
      val bitmap = g.glasses.capture()
      if (bitmap == null) {
        g.log.add(LogEntry(t0, false, "Match test: no photo", g.glasses.state.value.lastError ?: ""))
        return
      }
      val frames = g.embedder.embedCrops(bitmap)
      val area = g.registry.freshRoom()
      val config = MatchConfig(threshold = g.settings.threshold, margin = g.settings.margin)
      val all = g.registry.lampRefs(Embedder.MODEL_ID)
      val result = Matcher.match(frames, all, area, config)
      val unfiltered = Matcher.match(frames, all, null, config.copy(threshold = -1f, margin = 0f))
      val verdict =
          when (result) {
            is MatchResult.Match -> "would pick ${result.best.name} (${"%.2f".format(result.best.score)}, margin ${"%.2f".format(result.margin)})"
            is MatchResult.NoMatch -> "would do nothing (${result.reason})"
          }
      g.log.add(
          LogEntry(
              t0,
              result is MatchResult.Match,
              "Match test: $verdict",
              "room ${area ?: "unknown"} · need ≥ ${"%.2f".format(config.threshold)}, margin ≥ ${"%.2f".format(config.margin)} · all lamps: " +
                  unfiltered.ranked.joinToString { "${it.name} ${"%.2f".format(it.score)} (${it.litState})" },
              mapOf("total" to System.currentTimeMillis() - t0),
          ),
      )
    } finally {
      busy.unlock()
    }
  }

  private suspend fun runLocked(press: Press, preset: Action?) = coroutineScope {
    val t0 = System.currentTimeMillis()
    val timings = linkedMapOf<String, Long>()
    fun mark(name: String) {
      synchronized(timings) { timings[name] = System.currentTimeMillis() - t0 }
    }
    val gl = g.glasses.state.value
    if (!gl.connected) {
      g.speaker.errorBeep()
      val why =
          when {
            !gl.registered -> "App not registered with the glasses (Setup → Connect glasses)"
            !gl.device -> "No active glasses: wear them, open the case, check Bluetooth"
            else -> "Glasses session is ${gl.session.lowercase()}: ${gl.lastError ?: "starting"}"
          }
      g.log.add(LogEntry(t0, false, "Glasses not connected", why))
      g.glasses.start()
      return@coroutineScope
    }
    g.speaker.beep()

    val photo = async { g.glasses.capture().also { mark("photo") } }
    val room = async { g.registry.freshRoom().also { mark("room") } }
    val text: String
    val command: Command?
    if (preset != null) {
      text = "button: ${press.name.lowercase()}"
      command = Command(preset, replyLang())
    } else {
      val heard = async(start = CoroutineStart.UNDISPATCHED) { listen(t0).also { mark("speech") } }.await()
      text = heard.orEmpty()
      command = heard?.let { Grammar.parse(it) }
    }
    if (command == null) {
      photo.cancel()
      g.speaker.errorBeep()
      g.speaker.say(Grammar.notUnderstood(guessLang(text)), guessLang(text))
      g.log.add(LogEntry(t0, false, "Not understood", "Heard: \"$text\" · ${speechInfo(t0)}", timings))
      return@coroutineScope
    }

    val bitmap: Bitmap? = photo.await()
    if (bitmap == null) {
      g.speaker.errorBeep()
      g.speaker.say(Grammar.error(command.lang), command.lang)
      g.log.add(LogEntry(t0, false, "No photo", g.glasses.state.value.lastError ?: "The glasses camera did not answer", timings))
      return@coroutineScope
    }
    val frames = g.embedder.embedCrops(bitmap)
    mark("embed")
    val lamps = g.registry.lampRefs(Embedder.MODEL_ID)
    val area = room.await()
    val result = Matcher.match(frames, lamps, area, MatchConfig(threshold = g.settings.threshold, margin = g.settings.margin))
    mark("match")
    val top = result.ranked.take(3).joinToString { "${it.name} ${"%.2f".format(it.score)}" }

    when (result) {
      is MatchResult.NoMatch -> {
        g.speaker.errorBeep()
        g.speaker.say(Grammar.notSure(command.lang), command.lang)
        g.log.add(LogEntry(t0, false, "Not sure (${result.reason})", "\"$text\" · room ${area ?: "unknown"} · $top", timings))
      }
      is MatchResult.Match -> execute(command, result, text, area, top, t0, timings)
    }
  }

  private suspend fun execute(
      command: Command,
      match: MatchResult.Match,
      text: String,
      area: String?,
      top: String,
      t0: Long,
      timings: MutableMap<String, Long>,
  ) {
    try {
      val res = g.api.command(match.best.lampId, command.action.wire, match.best.score, match.margin, g.settings.deviceId, text)
      synchronized(timings) { timings["command"] = System.currentTimeMillis() - t0 }
      if (res.ok) {
        g.speaker.say(Grammar.reply(res.name ?: match.best.name, command.action, command.lang, res.state), command.lang)
        g.log.add(LogEntry(t0, true, "${res.name ?: match.best.name}: ${command.action.wire}", "\"$text\" · room ${area ?: "unknown"} · $top", timings))
      } else {
        g.speaker.say(Grammar.notSure(command.lang), command.lang)
        g.log.add(LogEntry(t0, false, "Refused by HA (${res.reason})", "score ${match.best.score} < ${res.threshold}", timings))
      }
    } catch (e: Exception) {
      Log.w("Lumos", "command failed", e)
      g.speaker.errorBeep()
      g.speaker.say(Grammar.error(command.lang), command.lang)
      g.log.add(LogEntry(t0, false, "Command failed", e.message ?: e.javaClass.simpleName, timings))
    }
  }

  private fun speechInfo(t0: Long): String =
      if (g.settings.speechSource == SpeechSource.PHONE) {
        "phone recognizer (${g.settings.phoneLanguage}): ${g.phoneListener.lastError ?: "no error"}"
      } else {
        val gl = g.glasses.state.value
        "glasses recognizer: ${gl.transcriptCount} transcripts since app start, speech ${if (gl.speech) "listening" else "not ready"}"
      }

  /** Listen only (no photo, no command) and log what was heard. */
  suspend fun testSpeech() {
    if (!busy.tryLock()) return
    try {
      val t0 = System.currentTimeMillis()
      g.speaker.beep()
      val text = listen(t0)
      val ms = System.currentTimeMillis() - t0
      val cmd = text?.let { Grammar.parse(it) }
      g.log.add(
          LogEntry(
              t0,
              text != null,
              "Speech test: ${cmd?.let { "${it.action.wire} (${it.lang})" } ?: "no command"}",
              "Heard: \"${text.orEmpty()}\" · ${speechInfo(t0)}",
              mapOf("speech" to ms),
          ),
      )
    } finally {
      busy.unlock()
    }
  }

  /** The first final transcript after the press (or the last partial when time runs out). */
  private suspend fun listen(pressAt: Long): String? {
    val timeout = (g.settings.listenSeconds * 1000).toLong()
    if (g.settings.speechSource == SpeechSource.PHONE) {
      return g.phoneListener.listen(g.settings.phoneLanguage, timeout)
    }
    // The glasses recognizer sends a partial and a final about every 6 s, often empty.
    // Wait for the first final with text; if only a partial with text came, wait a bit more.
    val windowMs = maxOf(timeout, 7_000L)
    var lastPartial: String? = null
    val texts =
        g.glasses.transcripts
            .filter { it.atMs >= pressAt - 300 && it.text.isNotBlank() }
            .onEach { if (!it.isFinal) lastPartial = it.text }
    val final = withTimeoutOrNull(windowMs) { texts.first { it.isFinal }.text }
    if (final != null) return final
    if (lastPartial != null) {
      withTimeoutOrNull(1_500) { texts.first { it.isFinal }.text }?.let { return it }
    }
    return lastPartial
  }

  private fun guessLang(text: String?): Lang =
      if (text != null && Regex("\\b(aan|uit|licht|zet|dit)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) Lang.NL
      else if (g.settings.phoneLanguage.startsWith("nl")) Lang.NL else Lang.EN
}
