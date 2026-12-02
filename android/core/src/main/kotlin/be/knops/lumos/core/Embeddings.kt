package be.knops.lumos.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

/** Vector helpers. The wire format is base64 of little-endian float16 values (see the HA integration). */
object Embeddings {

  fun l2Normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x * x
    val norm = sqrt(sum).toFloat()
    if (norm == 0f) return v.copyOf()
    return FloatArray(v.size) { v[it] / norm }
  }

  /** Cosine similarity. Both vectors must have the same size. */
  fun cosine(a: FloatArray, b: FloatArray): Float {
    require(a.size == b.size) { "Size mismatch: ${a.size} != ${b.size}" }
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in a.indices) {
      dot += a[i] * b[i]
      na += a[i] * a[i]
      nb += b[i] * b[i]
    }
    if (na == 0.0 || nb == 0.0) return 0f
    return (dot / (sqrt(na) * sqrt(nb))).toFloat()
  }

  fun encode(v: FloatArray): String {
    val buf = ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (x in v) buf.putShort(toHalf(x))
    return Base64.getEncoder().encodeToString(buf.array())
  }

  fun decode(s: String): FloatArray {
    val raw = Base64.getDecoder().decode(s)
    require(raw.size % 2 == 0) { "Odd byte count" }
    val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(raw.size / 2) { toFloat(buf.getShort()) }
  }

  /** IEEE 754 binary32 → binary16, round to nearest even. */
  fun toHalf(f: Float): Short {
    val bits = java.lang.Float.floatToRawIntBits(f)
    val sign = (bits ushr 16) and 0x8000
    val exp = (bits ushr 23) and 0xff
    var mant = bits and 0x7fffff
    if (exp == 0xff) return (sign or 0x7c00 or (if (mant != 0) 0x200 else 0)).toShort()
    var e = exp - 127 + 15
    if (e >= 0x1f) return (sign or 0x7c00).toShort()
    if (e <= 0) {
      if (e < -10) return sign.toShort()
      mant = mant or 0x800000
      val shift = 14 - e
      var half = mant ushr shift
      val rem = mant and ((1 shl shift) - 1)
      val mid = 1 shl (shift - 1)
      if (rem > mid || (rem == mid && (half and 1) == 1)) half++
      return (sign or half).toShort()
    }
    var half = (e shl 10) or (mant ushr 13)
    val rem = mant and 0x1fff
    if (rem > 0x1000 || (rem == 0x1000 && (half and 1) == 1)) half++
    return (sign or half).toShort()
  }

  fun toFloat(h: Short): Float {
    val bits = h.toInt() and 0xffff
    val sign = (bits and 0x8000) shl 16
    val exp = (bits ushr 10) and 0x1f
    val mant = bits and 0x3ff
    if (exp == 0) {
      // Zero or subnormal: mant × 2^-24
      val v = mant * 5.9604645e-8f
      return if (sign != 0) -v else v
    }
    val out =
        when {
          exp == 0x1f -> sign or 0x7f800000 or (mant shl 13)
          else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
    return java.lang.Float.intBitsToFloat(out)
  }
}
