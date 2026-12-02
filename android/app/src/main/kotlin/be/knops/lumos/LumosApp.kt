package be.knops.lumos

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.meta.wearable.dat.core.Wearables

class LumosApp : Application() {
  lateinit var graph: AppGraph
    private set

  private var wearablesReady = false

  override fun onCreate() {
    super.onCreate()
    CrashLog.install(this)
    graph = AppGraph(this)
    graph.start()
    initWearablesIfAllowed()
  }

  /** The DAT SDK needs the Bluetooth permission before initialize(). */
  @Synchronized
  fun initWearablesIfAllowed(): Boolean {
    if (wearablesReady) return true
    val granted =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    if (!granted) return false
    try {
      Wearables.initialize(this)
      wearablesReady = true
      graph.glasses.onSdkReady()
    } catch (e: Exception) {
      CrashLog.record(this, "Wearables.initialize", e)
      return false
    }
    return true
  }
}

val android.content.Context.graph: AppGraph
  get() = (applicationContext as LumosApp).graph
