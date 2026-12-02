package be.knops.lumos.glasses

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.inputs.Inputs
import com.meta.wearable.dat.inputs.addInputs
import com.meta.wearable.dat.inputs.removeInputs
import com.meta.wearable.dat.inputs.types.CapturePressType
import com.meta.wearable.dat.inputs.types.InputEvent
import com.meta.wearable.dat.inputs.types.InputSource
import com.meta.wearable.dat.inputs.types.InputsConfiguration
import com.meta.wearable.dat.speech.Speech
import com.meta.wearable.dat.speech.addSpeech
import com.meta.wearable.dat.speech.removeSpeech
import com.meta.wearable.dat.speech.types.TranscriptionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A press on the glasses. */
enum class Press { SHORT, DOUBLE, HOLD, TAP }

data class Transcript(val text: String, val isFinal: Boolean, val confidence: Float, val atMs: Long)

data class GlassesState(
    val sdkReady: Boolean = false,
    val registration: String = "unknown",
    val registered: Boolean = false,
    val session: String = "none",
    val stream: String = "none",
    val inputs: Boolean = false,
    val speech: Boolean = false,
    val lastError: String? = null,
    val lastEvent: String? = null,
    /** An active glasses device is available (connected, awake). */
    val device: Boolean = false,
    /** Newest first, with time. */
    val errors: List<String> = emptyList(),
    /** Last transcripts from the glasses recognizer, newest first. */
    val transcripts: List<String> = emptyList(),
    val transcriptCount: Int = 0,
    val lastTranscriptAt: Long = 0,
    val speechRestarts: Int = 0,
) {
  val connected: Boolean
    get() = session == "STARTED"
}

/**
 * The glasses: one DAT session with a small camera stream (kept alive for photo capture), the
 * Inputs capability (capture button, touchpad) and on-glasses Speech.
 *
 * The camera stream is compressed so it keeps running when the phone is locked; frames are not
 * decoded. A photo is taken with capturePhoto() at the moment of a command.
 */
class Glasses(private val context: Context, private val scope: CoroutineScope) {
  private val _state = MutableStateFlow(GlassesState())
  val state: StateFlow<GlassesState> = _state

  private val _presses = MutableSharedFlow<Press>(extraBufferCapacity = 8)
  val presses: SharedFlow<Press> = _presses

  private val _transcripts = MutableSharedFlow<Transcript>(replay = 1, extraBufferCapacity = 16)
  val transcripts: SharedFlow<Transcript> = _transcripts

  private val lock = Mutex()
  private var session: DeviceSession? = null
  private var camera: Camera? = null
  private var inputs: Inputs? = null
  private var speech: Speech? = null
  private val jobs = mutableListOf<Job>()
  private val speechJobs = mutableListOf<Job>()
  private var speechStartedAt = 0L
  private var watchdog: Job? = null
  private var wanted = false
  /** Created after Wearables.initialize() (the constructor needs an initialized SDK). */
  private val selector by lazy { AutoDeviceSelector() }
  private var retryJob: Job? = null
  private var retryDelayMs = 2_000L

  fun onSdkReady() {
    _state.update { it.copy(sdkReady = true) }
    scope.launch {
      Wearables.registrationState.collect { reg ->
        val registered = reg == RegistrationState.REGISTERED
        _state.update { it.copy(registration = reg.toString(), registered = registered) }
        maybeStart()
      }
    }
    // Like the DAT samples: a session can start only when there is an active device.
    scope.launch {
      runCatching {
        selector.activeDeviceFlow().collect { device ->
        _state.update { it.copy(device = device != null) }
        if (device != null) {
          retryDelayMs = 2_000L
          maybeStart()
        }
        }
      }.onFailure { error("device monitor: ${it.message ?: it.javaClass.simpleName}") }
    }
  }

  /** Start (or keep) the session. Safe to call again. */
  fun start() {
    wanted = true
    maybeStart()
  }

  /** Stop the current session and start a new one. */
  fun restart() {
    wanted = true
    retryDelayMs = 2_000L
    scope.launch {
      lock.withLock { teardown() }
      maybeStart()
    }
  }

  private fun maybeStart() {
    val st = _state.value
    if (wanted && st.sdkReady && st.registered && st.device && session == null) startSession()
  }

  /** Try again later, with a growing delay (max 60 s). */
  private fun scheduleRetry() {
    if (!wanted || retryJob?.isActive == true) return
    val wait = retryDelayMs
    retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
    retryJob = scope.launch {
      kotlinx.coroutines.delay(wait)
      maybeStart()
    }
  }

  fun stop() {
    wanted = false
    scope.launch { lock.withLock { teardown() } }
  }

  private fun startSession() {
    scope.launch {
      lock.withLock {
        if (session != null) return@withLock
        _state.update { it.copy(session = "CREATING") }
        Wearables.createSession(selector)
            .onSuccess { s ->
              session = s
              jobs += scope.launch { s.errors.collect { e -> error("session: ${e.description}") } }
              jobs +=
                  scope.launch {
                    s.state.collect { st ->
                      _state.update { it.copy(session = st.toString()) }
                      when (st) {
                        DeviceSessionState.STARTED -> {
                          retryDelayMs = 2_000L
                          attachAll(s)
                        }
                        DeviceSessionState.STOPPED -> scope.launch { lock.withLock { onStopped(s) } }
                        else -> Unit
                      }
                    }
                  }
              s.start()
            }
            .onFailure { e, _ ->
              _state.update { it.copy(session = "none") }
              error("create session: ${e.description}")
              scheduleRetry()
            }
      }
    }
  }

  private fun onStopped(s: DeviceSession) {
    if (session !== s) return
    teardown()
    scheduleRetry()
  }

  private fun teardown() {
    jobs.forEach { it.cancel() }
    jobs.clear()
    speechJobs.forEach { it.cancel() }
    speechJobs.clear()
    runCatching { camera?.close() }
    camera = null
    inputs = null
    speech = null
    runCatching { session?.stop() }
    session = null
    _state.update { it.copy(session = "none", stream = "none", inputs = false, speech = false) }
  }

  private fun attachAll(s: DeviceSession) {
    attachCamera(s)
    attachInputs(s)
    attachSpeech(s)
  }

  private fun attachCamera(s: DeviceSession) {
    if (camera != null) return
    s.addCamera(StreamConfiguration(videoQuality = VideoQuality.LOW, frameRate = 2, compressVideo = true))
        .onSuccess { cam ->
          camera = cam
          jobs += scope.launch { cam.stream.state.collect { st -> _state.update { it.copy(stream = st.toString()) } } }
          jobs += scope.launch { cam.stream.errorStream.collect { e -> error("stream: ${e.description}") } }
          // Frames are not used; collect so the SDK does not buffer them
          jobs += scope.launch { cam.stream.videoStream.collect { } }
          cam.stream.start().onFailure { e, _ -> error("stream start: ${e.description}") }
        }
        .onFailure { e, _ -> error("camera: ${e.description}") }
  }

  private fun attachInputs(s: DeviceSession) {
    if (inputs != null) return
    s.addInputs(
            InputsConfiguration(
                sources = setOf(InputSource.CAPTURE_BUTTON, InputSource.CAPTOUCH),
                consumeBack = false,
            ),
        )
        .onSuccess { inp ->
          inputs = inp
          _state.update { it.copy(inputs = true) }
          jobs += scope.launch { inp.events.collect { onInput(it) } }
        }
        .onFailure { e, _ -> error("inputs: ${e.description}") }
  }

  /** A photo can stop the Inputs capability; attach it again (see the DAT BirdSpotter sample). */
  private suspend fun reviveInputs() {
    lock.withLock {
      val s = session ?: return
      if (inputs == null) return
      inputs = null
      _state.update { it.copy(inputs = false) }
      s.removeInputs()
      attachInputs(s)
    }
  }

  private fun attachSpeech(s: DeviceSession) {
    if (speech != null) return
    s.addSpeech()
        .onSuccess { sp ->
          speech = sp
          speechJobs += scope.launch { sp.transcriptions.collect { r -> r?.let { onTranscript(it) } } }
          speechJobs += scope.launch { sp.state.collect { st -> _state.update { it.copy(speech = st.toString() == "STARTED" || st.toString() == "LISTENING") } } }
          speechJobs += scope.launch { sp.errors.collect { e -> e?.let { error("speech: ${it.description}") } } }
          speechStartedAt = System.currentTimeMillis()
          sp.start().onFailure { e, _ -> error("speech start: ${e.description}") }
        }
        .onFailure { e, _ -> error("speech: ${e.description}") }
    startWatchdog()
  }

  /**
   * The recognizer sends a partial and a final about every 6 s, even in silence. When nothing comes
   * for 15 s, restart it: first stop()/start() (reusable), then remove and add Speech again.
   */
  private fun startWatchdog() {
    if (watchdog?.isActive == true) return
    watchdog =
        scope.launch {
          var level = 0
          while (true) {
            kotlinx.coroutines.delay(5_000)
            val st = _state.value
            if (!st.connected || speech == null) continue
            val since = System.currentTimeMillis() - maxOf(st.lastTranscriptAt, speechStartedAt)
            if (since < 15_000) {
              level = 0
              continue
            }
            level++
            lock.withLock { restartSpeech(hard = level > 1) }
          }
        }
  }

  private suspend fun restartSpeech(hard: Boolean) {
    val s = session ?: return
    val sp = speech ?: return
    _state.update { it.copy(speechRestarts = it.speechRestarts + 1) }
    speechStartedAt = System.currentTimeMillis()
    if (!hard) {
      error("speech silent for 15 s: restart")
      sp.stop()
      kotlinx.coroutines.delay(300)
      sp.start().onFailure { e, _ -> error("speech restart: ${e.description}") }
      return
    }
    error("speech still silent: remove and add again")
    speechJobs.forEach { it.cancel() }
    speechJobs.clear()
    speech = null
    s.removeSpeech()
    attachSpeech(s)
  }

  private fun onInput(event: InputEvent) {
    val press =
        when (event) {
          is InputEvent.Capture ->
              when (event.pressType) {
                CapturePressType.SHORT_PRESS -> Press.SHORT
                CapturePressType.DOUBLE_PRESS -> Press.DOUBLE
                CapturePressType.HOLD -> Press.HOLD
                else -> null
              }
          is InputEvent.Select -> Press.TAP
          else -> null
        }
    _state.update { it.copy(lastEvent = event.toString().take(80)) }
    Log.i(TAG, "input $event → $press")
    press?.let { _presses.tryEmit(it) }
  }

  private fun onTranscript(r: TranscriptionResult) {
    val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
    val line = "$time ${if (r.isFinal) "final" else "partial"} ${"%.2f".format(r.confidence)} \"${r.text}\""
    _state.update {
      it.copy(
          transcripts = (listOf(line) + it.transcripts).take(12),
          transcriptCount = it.transcriptCount + 1,
          lastTranscriptAt = System.currentTimeMillis(),
      )
    }
    _transcripts.tryEmit(Transcript(r.text, r.isFinal, r.confidence, System.currentTimeMillis()))
  }

  /** For the debug screen and tests without glasses. */
  fun simulatePress(press: Press) {
    _presses.tryEmit(press)
  }

  /** Take one photo from the glasses camera. Null when the stream is not running. */
  suspend fun capture(timeoutMs: Long = 4_000): Bitmap? {
    val cam = camera ?: return null.also { error("capture: no camera stream") }
    // Wait a short time for a stream that is still starting (returns at once when it streams)
    withTimeoutOrNull(1_500) { cam.stream.state.first { it == StreamState.STREAMING } }
    var bitmap: Bitmap? = null
    withTimeoutOrNull(timeoutMs) {
      cam.stream
          .capturePhoto()
          .onSuccess { photo -> bitmap = decode(photo) }
          .onFailure { e, _ -> error("photo: ${e.description}") }
    }
    scope.launch { kotlinx.coroutines.delay(500); reviveInputsIfDown() }
    return bitmap
  }

  private suspend fun reviveInputsIfDown() {
    // If no input event arrives later, the user can still use the on-screen button.
    // Re-attaching is cheap, so do it after every photo.
    runCatching { reviveInputs() }.onFailure { Log.w(TAG, "revive inputs: ${it.message}") }
  }

  private suspend fun decode(photo: PhotoData): Bitmap? =
      withContext(Dispatchers.Default) {
        when (photo) {
          is PhotoData.Bitmap -> photo.bitmap
          is PhotoData.HEIC ->
              runCatching {
                    val buf = photo.data.duplicate()
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(buf)) { decoder, _, _ ->
                      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                  }
                  .getOrNull()
          else -> null
        }
      }

  private fun error(message: String) {
    Log.w(TAG, message)
    val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
    _state.update { it.copy(lastError = message, errors = (listOf("$time $message") + it.errors).take(10)) }
  }

  companion object {
    private const val TAG = "LumosGlasses"
  }
}
