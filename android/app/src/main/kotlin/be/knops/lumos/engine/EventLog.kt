package be.knops.lumos.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class LogEntry(
    val atMs: Long,
    val ok: Boolean,
    val title: String,
    val detail: String,
    val timings: Map<String, Long> = emptyMap(),
)

/** The last 50 commands, newest first. Shown in the app. */
class EventLog {
  private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
  val entries: StateFlow<List<LogEntry>> = _entries

  fun add(entry: LogEntry) = _entries.update { (listOf(entry) + it).take(50) }
}
