package be.knops.lumos

import android.app.Application
import be.knops.lumos.audio.PhoneListener
import be.knops.lumos.audio.Speaker
import be.knops.lumos.core.Action
import be.knops.lumos.data.Mode
import be.knops.lumos.data.RegistryCache
import be.knops.lumos.data.Settings
import be.knops.lumos.engine.CommandEngine
import be.knops.lumos.engine.EventLog
import be.knops.lumos.engine.Teacher
import be.knops.lumos.glasses.Glasses
import be.knops.lumos.glasses.Press
import be.knops.lumos.ha.HaAuth
import be.knops.lumos.ha.HaConnection
import be.knops.lumos.ha.LumosApi
import be.knops.lumos.vision.Embedder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** All long-lived objects. One instance per process (see [LumosApp]). */
class AppGraph(val app: Application) {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val settings = Settings(app)
  val http: OkHttpClient =
      OkHttpClient.Builder()
          .connectTimeout(10, TimeUnit.SECONDS)
          .pingInterval(25, TimeUnit.SECONDS)
          .build()
  val auth = HaAuth(http, settings)
  val ha = HaConnection(http, settings, auth, scope)
  val api = LumosApi(ha)
  val registry = RegistryCache(app, api, settings, scope, ha.status)
  val glasses = Glasses(app, scope)
  val embedder by lazy { Embedder(app) }
  val speaker = Speaker(app)
  val phoneListener = PhoneListener(app)
  val log = EventLog()
  val engine = CommandEngine(this)
  val teacher = Teacher(this)

  fun start() {
    ha.start()
    registry.start()
    scope.launch {
      glasses.presses.collect { press -> route(press) }
    }
  }

  private var pendingShort: Job? = null

  /** A press goes to the teach wizard when it is open, else to the command engine. */
  private fun route(press: Press) {
    if (teacher.isCapturing()) {
      if (press == settings.trigger.press || press == Press.SHORT) scope.launch { teacher.capture() }
      return
    }
    if (!settings.armed) return
    when (settings.mode) {
      Mode.VOICE -> if (press == settings.trigger.press) scope.launch { engine.run(press) }
      Mode.BUTTON ->
          when (press) {
            // The SDK sends SHORT_PRESS before DOUBLE_PRESS: wait to see if a double press follows.
            Press.SHORT, Press.TAP -> {
              pendingShort?.cancel()
              pendingShort = scope.launch {
                delay(400)
                engine.run(press, Action.TOGGLE)
              }
            }
            Press.DOUBLE -> {
              pendingShort?.cancel()
              scope.launch { engine.run(press, Action.OFF) }
            }
            Press.HOLD -> {
              pendingShort?.cancel()
              scope.launch { engine.run(press, Action.ON) }
            }
          }
    }
  }
}
