package be.knops.lumos.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import be.knops.lumos.AppGraph
import be.knops.lumos.data.Mode
import be.knops.lumos.data.SpeechSource
import be.knops.lumos.data.Trigger
import be.knops.lumos.engine.TeachPhase
import be.knops.lumos.glasses.Press
import be.knops.lumos.graph
import be.knops.lumos.ha.HaEntityState
import be.knops.lumos.ha.HaStatus
import be.knops.lumos.ha.Lamp
import be.knops.lumos.ha.RoomEntity
import be.knops.lumos.vision.Embedder
import com.meta.wearable.dat.core.types.Permission
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private enum class Tab(val label: String) { HOME("Home"), LAMPS("Lamps"), SETUP("Setup") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LumosAppUi(activity: MainActivity) {
  val g = activity.graph
  var tab by rememberSaveable { mutableStateOf(if (g.settings.loggedIn) Tab.HOME else Tab.SETUP) }
  val teach by g.teacher.state.collectAsStateWithLifecycle()

  Scaffold(
      topBar = { TopAppBar(title = { Text("Lumos") }) },
      bottomBar = {
        NavigationBar {
          Tab.entries.forEach { t ->
            NavigationBarItem(
                selected = tab == t,
                onClick = { tab = t },
                icon = {
                  Icon(
                      when (t) {
                        Tab.HOME -> Icons.Filled.Home
                        Tab.LAMPS -> Icons.Filled.Lightbulb
                        Tab.SETUP -> Icons.Filled.Settings
                      },
                      contentDescription = null,
                  )
                },
                label = { Text(t.label) },
            )
          }
        }
      },
  ) { pad ->
    Column(Modifier.padding(pad).fillMaxSize()) {
      if (teach.phase != TeachPhase.IDLE) {
        TeachScreen(g)
      } else {
        when (tab) {
          Tab.HOME -> HomeScreen(g)
          Tab.LAMPS -> LampsScreen(g)
          Tab.SETUP -> SetupScreen(g, activity)
        }
      }
    }
  }
}

// Home -----------------------------------------------------------------------

@Composable
private fun HomeScreen(g: AppGraph) {
  val ha by g.ha.status.collectAsStateWithLifecycle()
  val gl by g.glasses.state.collectAsStateWithLifecycle()
  val room by g.registry.room.collectAsStateWithLifecycle()
  val log by g.log.entries.collectAsStateWithLifecycle()
  val lamps by g.registry.lamps.collectAsStateWithLifecycle()
  val version by g.settings.version.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()

  LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    item {
      Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          StatusRow("Home Assistant", haText(ha), ha is HaStatus.Connected)
          StatusRow(
              "Glasses",
              when {
                !gl.registered -> "not registered (${gl.registration.lowercase()})"
                !gl.device -> "registered, no active device"
                else -> "session ${gl.session.lowercase()}, stream ${gl.stream.lowercase()}"
              },
              gl.connected,
          )
          StatusRow("Button", if (gl.inputs) "listening" else "not ready", gl.inputs)
          StatusRow("Speech", if (g.settings.speechSource == SpeechSource.PHONE) "phone recognizer" else if (gl.speech) "glasses, listening" else "glasses, not ready", g.settings.speechSource == SpeechSource.PHONE || gl.speech)
          StatusRow("Room", room?.let { "${it.areaName ?: "unknown"}${if (it.fresh) "" else " (old)"}" } ?: "unknown", room?.fresh == true)
          StatusRow("Lamps", "${lamps.size} taught", lamps.isNotEmpty())
          gl.lastError?.let { Text("Last glasses error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
      }
    }
    item {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Armed", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(checked = version >= 0 && g.settings.armed, onCheckedChange = { g.settings.armed = it })
      }
      Text(
          if (g.settings.mode == Mode.BUTTON) "Look at a lamp. Capture button: short press = toggle, double press = off, hold = on."
          else "Press the ${g.settings.trigger.label.lowercase()}, then say “turn this light on”.",
          style = MaterialTheme.typography.bodyMedium,
      )
    }
    item {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
          scope.launch {
            if (g.settings.mode == Mode.BUTTON) g.engine.run(Press.SHORT, be.knops.lumos.core.Action.TOGGLE)
            else g.engine.run(g.settings.trigger.press)
          }
        }) { Text("Test now") }
        OutlinedButton(onClick = { scope.launch { g.engine.testMatch() } }) { Text("Test match") }
        if (g.settings.mode == Mode.VOICE) OutlinedButton(onClick = { scope.launch { g.engine.testSpeech() } }) { Text("Test speech") }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { g.glasses.restart() }) { Text("Reconnect glasses") }
      }
    }
    item { Text("Recent commands", style = MaterialTheme.typography.titleMedium) }
    if (log.isEmpty()) item { Text("No commands yet.", style = MaterialTheme.typography.bodyMedium) }
    items(log) { e ->
      Column(Modifier.fillMaxWidth()) {
        Text(
            "${DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(e.atMs))}  ${if (e.ok) "✓" else "✗"} ${e.title}",
            fontWeight = FontWeight.SemiBold,
            color = if (e.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
        Text(e.detail, style = MaterialTheme.typography.bodySmall)
        if (e.timings.isNotEmpty()) Text(e.timings.entries.joinToString { "${it.key} ${it.value} ms" }, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(Modifier.padding(top = 8.dp))
      }
    }
  }
}

private fun haText(s: HaStatus) =
    when (s) {
      is HaStatus.Connected -> "connected (${s.url})"
      HaStatus.Connecting -> "connecting…"
      HaStatus.NeedsLogin -> "log in on the Setup tab"
      is HaStatus.Failed -> "error: ${s.message}"
    }

@Composable
private fun StatusRow(label: String, value: String, ok: Boolean) {
  Row(Modifier.fillMaxWidth()) {
    Text(if (ok) "●" else "○", color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
    Spacer(Modifier.width(8.dp))
    Text(label, Modifier.width(120.dp), fontWeight = FontWeight.SemiBold)
    Text(value, style = MaterialTheme.typography.bodyMedium)
  }
}

// Lamps ------------------------------------------------------------------------

@Composable
private fun LampsScreen(g: AppGraph) {
  val lamps by g.registry.lamps.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var picking by remember { mutableStateOf(false) }
  var lights by remember { mutableStateOf<List<HaEntityState>>(emptyList()) }
  var error by remember { mutableStateOf<String?>(null) }
  var confirmDelete by remember { mutableStateOf<Lamp?>(null) }

  Column(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      if (lamps.isEmpty()) item { Text("No lamps yet. Tap “Add lamp”, pick a light or a switch, then teach it with the glasses.") }
      error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
      items(lamps, key = { it.id }) { lamp ->
        val current = lamp.references.filter { it.modelId == Embedder.MODEL_ID }
        val stale = lamp.references.size - current.size
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              lamp.references.firstOrNull { it.thumb != null }?.thumb?.let { Thumb(it) }
              Spacer(Modifier.width(12.dp))
              Column(Modifier.weight(1f)) {
                Text(lamp.name, style = MaterialTheme.typography.titleMedium)
                Text("${lamp.entityId} · area ${lamp.areaId ?: "none"}", style = MaterialTheme.typography.bodySmall)
                Text("${current.count { it.state == "on" }} on · ${current.count { it.state == "off" }} off photos", style = MaterialTheme.typography.bodySmall)
                if (stale > 0) Text("$stale photos from an old model: teach again", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (lamp.areaId == null) Text("No area: the room filter cannot use this lamp", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              TextButton(onClick = { scope.launch { g.teacher.begin(lamp, replace = false) } }) { Text("Add photos") }
              TextButton(onClick = { scope.launch { g.teacher.begin(lamp, replace = true) } }) { Text("Teach again") }
              TextButton(onClick = { confirmDelete = lamp }) { Text("Delete") }
            }
          }
        }
      }
    }
    ExtendedFloatingActionButton(
        onClick = {
          scope.launch {
            runCatching { g.api.lights() }
                .onSuccess {
                  val taught = lamps.map { l -> l.entityId }.toSet()
                  lights = it.filter { l -> l.entityId !in taught }
                  picking = true
                  error = null
                }
                .onFailure { error = "Could not load lights: ${it.message}" }
          }
        },
        modifier = Modifier.align(Alignment.End).padding(16.dp),
    ) {
      Text("Add lamp")
    }
  }

  if (picking) {
    var query by remember { mutableStateOf("") }
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val shown =
        lights.filter { l ->
          val hay = "${l.friendlyName} ${l.entityId}".lowercase()
          words.all { it in hay }
        }
    AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text("Pick a light or switch") },
        text = {
          Column {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search") },
                placeholder = { Text("name, room or entity id") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("${shown.size} of ${lights.size}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
            LazyColumn(Modifier.height(380.dp)) {
              items(shown, key = { it.entityId }) { l ->
                Column(
                    Modifier.fillMaxWidth().clickable {
                      picking = false
                      scope.launch {
                        runCatching { g.api.upsertLamp(l.entityId) }
                            .onSuccess { lamp -> g.teacher.begin(lamp, replace = false) }
                            .onFailure { error = it.message }
                      }
                    }.padding(vertical = 10.dp),
                ) {
                  Text(l.friendlyName)
                  Text(
                      "${if (l.entityId.startsWith("switch.")) "Switch" else "Light"} · ${l.entityId} · ${l.state}",
                      style = MaterialTheme.typography.bodySmall,
                  )
                }
              }
            }
          }
        },
        confirmButton = { TextButton(onClick = { picking = false }) { Text("Close") } },
    )
  }

  confirmDelete?.let { lamp ->
    AlertDialog(
        onDismissRequest = { confirmDelete = null },
        title = { Text("Delete ${lamp.name}?") },
        text = { Text("This removes the lamp and its photos from Lumos. The light stays in Home Assistant.") },
        confirmButton = {
          TextButton(onClick = {
            confirmDelete = null
            scope.launch { runCatching { g.api.deleteLamp(lamp.id) }.onFailure { error = it.message } }
          }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun Thumb(b64: String) {
  val bmp = remember(b64) { runCatching { Base64.decode(b64, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull() }
  bmp?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(56.dp)) }
}

// Teach ------------------------------------------------------------------------

@Composable
private fun TeachScreen(g: AppGraph) {
  val st by g.teacher.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val lamp = st.lamp ?: return
  Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Teach: ${lamp.name}", style = MaterialTheme.typography.headlineSmall)
    Text(
        when (st.phase) {
          TeachPhase.ON -> "Step 1 of 2: lamp ON"
          TeachPhase.OFF -> "Step 2 of 2: lamp OFF"
          TeachPhase.UPLOADING -> "Saving…"
          TeachPhase.DONE -> "Done"
          TeachPhase.IDLE -> ""
        },
        style = MaterialTheme.typography.titleMedium,
    )
    st.message?.let { Text(it) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      items(st.shots) { shot ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Image(shot.bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(96.dp).clickable { g.teacher.removeShot(shot) })
          Text(shot.state, style = MaterialTheme.typography.bodySmall)
        }
      }
    }
    if (st.shots.isNotEmpty() && (st.phase == TeachPhase.ON || st.phase == TeachPhase.OFF)) Text("Tap a photo to remove it.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      when (st.phase) {
        TeachPhase.ON, TeachPhase.OFF -> {
          Button(enabled = !st.busy, onClick = { scope.launch { g.teacher.capture() } }) { Text(if (st.busy) "Taking photo…" else "Take photo") }
          OutlinedButton(enabled = g.teacher.canGoOn(), onClick = { scope.launch { g.teacher.next() } }) {
            Text(if (st.phase == TeachPhase.ON) "Next: lamp off" else "Save")
          }
          TextButton(onClick = { g.teacher.cancel() }) { Text("Cancel") }
        }
        TeachPhase.DONE -> Button(onClick = { g.teacher.cancel() }) { Text("Close") }
        else -> Unit
      }
    }
  }
}

// Setup ------------------------------------------------------------------------

@Composable
private fun SetupScreen(g: AppGraph, activity: MainActivity) {
  val s = g.settings
  val version by s.version.collectAsStateWithLifecycle()
  val ha by g.ha.status.collectAsStateWithLifecycle()
  val gl by g.glasses.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var local by remember { mutableStateOf(s.localUrl) }
  var remote by remember { mutableStateOf(s.remoteUrl) }
  var name by remember { mutableStateOf(s.deviceName) }
  var roomEntities by remember { mutableStateOf<List<RoomEntity>>(emptyList()) }
  var note by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(ha) {
    if (ha is HaStatus.Connected) roomEntities = runCatching { g.api.roomEntities() }.getOrDefault(emptyList())
  }

  Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    note?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }

    Section("1. Home Assistant")
    OutlinedTextField(local, { local = it }, label = { Text("Local URL (optional)") }, placeholder = { Text("http://192.168.1.10:8123") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(remote, { remote = it }, label = { Text("Remote URL") }, placeholder = { Text("https://home.example.com") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
    Text("The app tries the local URL first, then the remote URL.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = {
        s.localUrl = local
        s.remoteUrl = remote
        val base = s.urls.lastOrNull()
        if (base == null) note = "Enter a URL first." else activity.openLogin(base)
      }) { Text(if (s.loggedIn) "Save and log in again" else "Save and log in") }
      if (version >= 0 && s.loggedIn) OutlinedButton(onClick = { s.logout() }) { Text("Log out") }
    }
    Text("Status: ${haText(ha)}", style = MaterialTheme.typography.bodySmall)

    Section("2. Glasses")
    Text("Registration: ${gl.registration.lowercase()}", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { activity.startRegistration() }) { Text(if (gl.registered) "Register again" else "Connect glasses") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { scope.launch { note = "Camera: ${activity.requestWearablePermission(Permission.CAMERA)}" } }) { Text("Allow camera") }
      OutlinedButton(onClick = { scope.launch { note = "Microphone: ${activity.requestWearablePermission(Permission.MICROPHONE)}" } }) { Text("Allow microphone") }
    }

    Section("3. This phone and room")
    OutlinedTextField(name, { name = it; s.deviceName = it }, label = { Text("Phone name in Home Assistant") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("Room entity (room_presence sensor that follows this phone):")
    if (roomEntities.isEmpty()) Text("No room_presence sensors found (or not connected).", style = MaterialTheme.typography.bodySmall)
    (listOf<RoomEntity?>(null) + roomEntities).forEach { e ->
      Row(
          Modifier.fillMaxWidth().clickable {
            s.roomEntity = e?.entityId
            scope.launch { runCatching { g.api.setDevice(s.deviceId, s.deviceName, s.roomEntity) }.onFailure { note = it.message } }
          },
          verticalAlignment = Alignment.CenterVertically,
      ) {
        RadioButton(selected = version >= 0 && s.roomEntity == e?.entityId, onClick = null)
        Text(e?.let { "${it.name} (${it.state})" } ?: "No room filter")
      }
    }

    Section("4. Mode, trigger and speech")
    Mode.entries.forEach { m ->
      Row(Modifier.fillMaxWidth().clickable { s.mode = m }, verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = version >= 0 && s.mode == m, onClick = null)
        Text(m.label)
      }
    }
    HorizontalDivider()
    Text("Voice mode only:", style = MaterialTheme.typography.bodySmall)
    Trigger.entries.forEach { t ->
      Row(Modifier.fillMaxWidth().clickable { s.trigger = t }, verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = version >= 0 && s.trigger == t, onClick = null)
        Text(t.label)
      }
    }
    HorizontalDivider()
    SpeechSource.entries.forEach { src ->
      Row(Modifier.fillMaxWidth().clickable { s.speechSource = src }, verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = version >= 0 && s.speechSource == src, onClick = null)
        Text(src.label)
      }
    }
    Text("Language (phone recognizer, and spoken replies)", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf("nl-BE", "en-US").forEach { lang ->
        Row(Modifier.clickable { s.phoneLanguage = lang }, verticalAlignment = Alignment.CenterVertically) {
          RadioButton(selected = version >= 0 && s.phoneLanguage == lang, onClick = null)
          Text(lang)
        }
      }
    }
    Text("Listen time: ${"%.1f".format(s.listenSeconds)} s")
    Slider(value = s.listenSeconds, onValueChange = { s.listenSeconds = it }, valueRange = 2f..6f)

    Section("5. Matching")
    Text("Minimum score: ${"%.2f".format(s.threshold)}")
    Slider(value = s.threshold, onValueChange = { s.threshold = it }, valueRange = 0.6f..0.95f)
    Text("Minimum margin to the second lamp: ${"%.2f".format(s.margin)}")
    Slider(value = s.margin, onValueChange = { s.margin = it }, valueRange = 0.01f..0.2f)

    Section("Debug")
    Text("Last glasses event: ${gl.lastEvent ?: "none"}", style = MaterialTheme.typography.bodySmall)
    Text("Glasses: sdk ${gl.sdkReady}, registered ${gl.registered}, device ${gl.device}, session ${gl.session}, stream ${gl.stream}, inputs ${gl.inputs}, speech ${gl.speech}", style = MaterialTheme.typography.bodySmall)
    gl.errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Text("Glasses speech: ${gl.transcriptCount} transcripts, ${gl.speechRestarts} restarts", style = MaterialTheme.typography.titleSmall)
    if (gl.lastTranscriptAt > 0) Text("Last transcript ${(System.currentTimeMillis() - gl.lastTranscriptAt) / 1000} s ago", style = MaterialTheme.typography.bodySmall)
    if (gl.transcripts.isEmpty()) Text("Nothing received yet. Speak while the glasses are on.", style = MaterialTheme.typography.bodySmall)
    gl.transcripts.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { g.glasses.simulatePress(Press.SHORT) }) { Text("Simulate press") }
      OutlinedButton(onClick = { g.ha.reconnect() }) { Text("Reconnect HA") }
    }
    Text("Device id: ${s.deviceId}", style = MaterialTheme.typography.bodySmall)
    var crash by remember { mutableStateOf(be.knops.lumos.CrashLog.read(activity)) }
    crash?.let { text ->
      Text("Last crash", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
      Text(text, style = MaterialTheme.typography.bodySmall)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
          val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
          cm.setPrimaryClip(android.content.ClipData.newPlainText("Lumos crash", text))
        }) { Text("Copy") }
        TextButton(onClick = {
          be.knops.lumos.CrashLog.clear(activity)
          crash = null
        }) { Text("Clear") }
      }
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
private fun Section(title: String) {
  Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}
