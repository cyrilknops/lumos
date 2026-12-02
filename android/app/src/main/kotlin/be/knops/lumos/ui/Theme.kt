package be.knops.lumos.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Bulb = Color(0xFFFFBF1F)
private val HaBlue = Color(0xFF0AA2E6)

@Composable
fun LumosTheme(content: @Composable () -> Unit) {
  val colors =
      if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Bulb, onPrimary = Color(0xFF151A21), secondary = HaBlue, background = Color(0xFF101318), surface = Color(0xFF171C23))
      } else {
        lightColorScheme(primary = Color(0xFF8A5A00), secondary = HaBlue)
      }
  MaterialTheme(colorScheme = colors, content = content)
}
