package be.knops.lumos.core

import java.text.Normalizer
import java.util.Locale

enum class Action(val wire: String) {
  ON("on"),
  OFF("off"),
  TOGGLE("toggle"),
}

enum class Lang { EN, NL }

data class Command(val action: Action, val lang: Lang)

/**
 * Fixed command grammar in English and Dutch.
 *
 * Accepted (case and punctuation are ignored):
 * - EN: "turn (this|the) (light|lamp) on", "light on", "lights on", "switch on", "on" (and "off")
 * - NL: "zet (dit|deze|de) (licht|lamp) aan", "licht aan", "lamp aan", "aan" (and "uit")
 * - Toggle: "switch (this) light", "toggle", "schakel (dit) licht", "wissel"
 */
object Grammar {
  // "set", "it", "that", "let", "lit": how an English recognizer often hears "zet dit licht aan"
  private val EN_WORDS =
      setOf("turn", "this", "the", "light", "lights", "lamp", "switch", "please", "toggle", "set", "it", "that", "let", "lit", "a")
  private val NL_WORDS = setOf("zet", "dit", "deze", "de", "het", "licht", "lamp", "doe", "schakel", "wissel", "eens", "aub")

  fun parse(text: String): Command? {
    val words = normalize(text)
    if (words.isEmpty() || words.size > 8) return null

    val hasNl = words.any { it in setOf("aan", "uit", "zet", "dit", "deze", "licht", "schakel", "wissel", "doe") }
    val hasEn = words.any { it in setOf("on", "off", "turn", "this", "light", "lights", "toggle") }
    val lang = if (hasNl && !hasEn) Lang.NL else Lang.EN

    val on = words.count { it == "on" || it == "aan" }
    val off = words.count { it == "off" || it == "uit" }
    val toggle = words.any { it == "toggle" || it == "wissel" } || (words.firstOrNull() in setOf("switch", "schakel") && on == 0 && off == 0)

    val known = EN_WORDS + NL_WORDS + setOf("on", "off", "aan", "uit")
    // Reject sentences with many unknown words: probably not a command
    if (words.count { it !in known } > 1) return null

    return when {
      on > 0 && off == 0 -> Command(Action.ON, lang)
      off > 0 && on == 0 -> Command(Action.OFF, lang)
      toggle && on == 0 && off == 0 -> Command(Action.TOGGLE, lang)
      else -> null
    }
  }

  private fun normalize(text: String): List<String> {
    val plain = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    return plain.split(Regex("[^a-z]+")).filter { it.isNotBlank() }
  }

  /** The spoken reply, in the language of the command. */
  fun reply(name: String, action: Action, lang: Lang, newState: String?): String {
    val state = newState ?: action.wire
    return when (lang) {
      Lang.EN -> "$name ${if (state == "on") "on" else if (state == "off") "off" else "switched"}"
      Lang.NL -> "$name ${if (state == "on") "aan" else if (state == "off") "uit" else "geschakeld"}"
    }
  }

  fun notSure(lang: Lang): String = if (lang == Lang.NL) "Niet zeker" else "Not sure"

  fun notUnderstood(lang: Lang): String = if (lang == Lang.NL) "Niet begrepen" else "Not understood"

  fun error(lang: Lang): String = if (lang == Lang.NL) "Dat lukte niet" else "That did not work"
}
