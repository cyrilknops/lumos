package be.knops.lumos.vision

import android.content.Context
import android.graphics.Bitmap
import be.knops.lumos.core.Embeddings
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * On-device image embeddings (MediaPipe Image Embedder, MobileNetV3 small).
 *
 * [MODEL_ID] is stored with each reference in Home Assistant. A new model needs a new id; old
 * references then do not match and the app asks for a re-teach.
 */
class Embedder(context: Context) {
  companion object {
    const val MODEL_ID = "mnv3s-f32-v1"
    private const val MODEL_FILE = "mobilenet_v3_small.tflite"
  }

  private val embedder: ImageEmbedder =
      ImageEmbedder.createFromOptions(
          context,
          ImageEmbedder.ImageEmbedderOptions.builder()
              .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_FILE).build())
              .setRunningMode(RunningMode.IMAGE)
              .setL2Normalize(true)
              .setQuantize(false)
              .build(),
      )

  @Synchronized
  fun embed(bitmap: Bitmap): FloatArray {
    val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
    val result = embedder.embed(BitmapImageBuilder(argb).build())
    return Embeddings.l2Normalize(result.embeddingResult().embeddings()[0].floatEmbedding())
  }

  /** Full frame and the centre 50 %. You look at the lamp, so it is near the centre. */
  fun embedCrops(bitmap: Bitmap): List<FloatArray> = listOf(embed(bitmap), embed(centreCrop(bitmap, 0.5f)))

  fun centreCrop(bitmap: Bitmap, fraction: Float): Bitmap {
    val w = (bitmap.width * fraction).toInt().coerceAtLeast(1)
    val h = (bitmap.height * fraction).toInt().coerceAtLeast(1)
    return Bitmap.createBitmap(bitmap, (bitmap.width - w) / 2, (bitmap.height - h) / 2, w, h)
  }

  /** A small JPEG thumbnail (96 px wide) as base64, for the lamp list in the app. */
  fun thumbnail(bitmap: Bitmap): String {
    val scale = 96f / bitmap.width
    val small = Bitmap.createScaledBitmap(bitmap, 96, (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 70, out)
    return Base64.getEncoder().encodeToString(out.toByteArray())
  }
}
