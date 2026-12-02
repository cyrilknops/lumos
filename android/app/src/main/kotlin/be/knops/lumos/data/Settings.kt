package be.knops.lumos.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import be.knops.lumos.glasses.Press
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Trigger(val press: Press, val label: String) {
  CAPTURE_SHORT(Press.SHORT, "Capture button: short press"),
  CAPTURE_DOUBLE(Press.DOUBLE, "Capture button: double press"),
  TOUCHPAD_TAP(Press.TAP, "Touchpad: tap"),
}

enum class Mode(val label: String) {
  BUTTON("Button only: short press = toggle, double press = off, hold = on"),
  VOICE("Voice: press, then say the command"),
}

enum class SpeechSource(val label: String) {
  GLASSES("Glasses (on-device speech)"),
  PHONE("Phone recognizer (glasses mic over Bluetooth)"),
}

/** App settings. Tokens are kept in encrypted preferences. */
class Settings(context: Context) {
  private val prefs: SharedPreferences = context.getSharedPreferences("lumos", Context.MODE_PRIVATE)
  private val secure: SharedPreferences =
      EncryptedSharedPreferences.create(
          context,
          "lumos_secure",
          MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
          EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
          EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
      )

  /** Increments on each change, so the UI and the connection can react. */
  private val _version = MutableStateFlow(0)
  val version: StateFlow<Int> = _version

  private fun changed() {
    _version.value++
  }

  private fun str(key: String, def: String = "") = prefs.getString(key, def) ?: def

  private fun put(block: SharedPreferences.Editor.() -> Unit) {
    prefs.edit(action = block)
    changed()
  }

  val deviceId: String
    get() =
        str("device_id").ifEmpty {
          val id = "lumos-" + UUID.randomUUID().toString().replace("-", "").take(16)
          prefs.edit { putString("device_id", id) }
          id
        }

  var deviceName: String
    get() = str("device_name", Build.MODEL ?: "Android")
    set(v) = put { putString("device_name", v) }

  /** For example http://192.168.1.10:8123. Optional. */
  var localUrl: String
    get() = str("local_url")
    set(v) = put { putString("local_url", v.trim().trimEnd('/')) }

  /** For example https://home.knops.be */
  var remoteUrl: String
    get() = str("remote_url")
    set(v) = put { putString("remote_url", v.trim().trimEnd('/')) }

  val urls: List<String>
    get() = listOf(localUrl, remoteUrl).filter { it.isNotBlank() }.distinct()

  var roomEntity: String?
    get() = prefs.getString("room_entity", null)
    set(v) = put { putString("room_entity", v) }

  var trigger: Trigger
    get() = runCatching { Trigger.valueOf(str("trigger", Trigger.CAPTURE_SHORT.name)) }.getOrDefault(Trigger.CAPTURE_SHORT)
    set(v) = put { putString("trigger", v.name) }

  var mode: Mode
    get() = runCatching { Mode.valueOf(str("mode", Mode.BUTTON.name)) }.getOrDefault(Mode.BUTTON)
    set(v) = put { putString("mode", v.name) }

  var speechSource: SpeechSource
    get() = runCatching { SpeechSource.valueOf(str("speech", SpeechSource.GLASSES.name)) }.getOrDefault(SpeechSource.GLASSES)
    set(v) = put { putString("speech", v.name) }

  /** Language for the phone recognizer, for example nl-BE or en-US. */
  var phoneLanguage: String
    get() = str("phone_language", "nl-BE")
    set(v) = put { putString("phone_language", v) }

  var listenSeconds: Float
    get() = prefs.getFloat("listen_s", 3.5f)
    set(v) = put { putFloat("listen_s", v) }

  var threshold: Float
    get() = prefs.getFloat("threshold", 0.78f)
    set(v) = put { putFloat("threshold", v) }

  var margin: Float
    get() = prefs.getFloat("margin", 0.06f)
    set(v) = put { putFloat("margin", v) }

  /** Armed: the button switches lamps. Off: the glasses stay connected but presses are ignored. */
  var armed: Boolean
    get() = prefs.getBoolean("armed", true)
    set(v) = put { putBoolean("armed", v) }

  // Tokens -------------------------------------------------------------------

  var accessToken: String?
    get() = secure.getString("access_token", null)
    set(v) = secure.edit { putString("access_token", v) }

  var refreshToken: String?
    get() = secure.getString("refresh_token", null)
    set(v) {
      secure.edit { putString("refresh_token", v) }
      changed()
    }

  var tokenExpiresAt: Long
    get() = secure.getLong("token_expires_at", 0L)
    set(v) = secure.edit { putLong("token_expires_at", v) }

  val loggedIn: Boolean
    get() = !refreshToken.isNullOrEmpty()

  fun logout() {
    secure.edit { clear() }
    changed()
  }
}
