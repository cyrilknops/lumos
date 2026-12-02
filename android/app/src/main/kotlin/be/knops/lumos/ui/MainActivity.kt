package be.knops.lumos.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.browser.customtabs.CustomTabsIntent
import androidx.lifecycle.lifecycleScope
import be.knops.lumos.LumosApp
import be.knops.lumos.graph
import be.knops.lumos.service.LumosService
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MainActivity : ComponentActivity() {
  private val androidPermissions =
      arrayOf(
          Manifest.permission.BLUETOOTH_CONNECT,
          Manifest.permission.RECORD_AUDIO,
          Manifest.permission.POST_NOTIFICATIONS,
      )

  private val permissionLauncher =
      registerForActivityResult(RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.BLUETOOTH_CONNECT] == true) {
          (application as LumosApp).initWearablesIfAllowed()
          LumosService.start(this)
        }
      }

  private var wearableCont: CancellableContinuation<PermissionStatus>? = null
  private val wearableMutex = Mutex()
  private val wearablePermissionLauncher =
      registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
        wearableCont?.resume(result.getOrDefault(PermissionStatus.Denied))
        wearableCont = null
      }

  /** Asks the Meta AI app for a glasses permission (camera, microphone). */
  suspend fun requestWearablePermission(permission: Permission): PermissionStatus =
      wearableMutex.withLock {
        suspendCancellableCoroutine { cont ->
          wearableCont = cont
          cont.invokeOnCancellation { wearableCont = null }
          wearablePermissionLauncher.launch(permission)
        }
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    permissionLauncher.launch(androidPermissions)
    handleIntent(intent)
    setContent { LumosTheme { LumosAppUi(this) } }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleIntent(intent)
  }

  private fun handleIntent(intent: Intent?) {
    val uri = intent?.data ?: return
    if (uri.scheme == "lumos" && uri.host == "auth-callback") {
      lifecycleScope.launch {
        runCatching { graph.auth.handleCallback(uri) }
            .onSuccess { Toast.makeText(this@MainActivity, "Logged in to Home Assistant", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(this@MainActivity, "Login failed: ${it.message}", Toast.LENGTH_LONG).show() }
      }
    }
  }

  fun openLogin(baseUrl: String) {
    val uri: Uri = graph.auth.authorizeUri(baseUrl)
    CustomTabsIntent.Builder().build().launchUrl(this, uri)
  }

  fun startRegistration() {
    if ((application as LumosApp).initWearablesIfAllowed()) Wearables.startRegistration(this)
    else permissionLauncher.launch(androidPermissions)
  }
}
