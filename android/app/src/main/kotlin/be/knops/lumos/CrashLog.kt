package be.knops.lumos

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves the last crash (or caught start-up error) to a file. Setup → Debug shows it after a restart. */
object CrashLog {
  private fun file(context: Context) = File(context.filesDir, "last_crash.txt")

  fun install(context: Context) {
    val app = context.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
      runCatching { record(app, "crash in ${thread.name}", error) }
      previous?.uncaughtException(thread, error)
    }
  }

  fun record(context: Context, where: String, error: Throwable) {
    val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
    file(context).writeText("$time $where\n${trace.take(6000)}")
  }

  fun read(context: Context): String? = file(context).takeIf { it.exists() }?.readText()

  fun clear(context: Context) {
    file(context).delete()
  }
}
