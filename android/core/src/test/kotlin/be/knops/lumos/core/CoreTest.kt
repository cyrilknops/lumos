package be.knops.lumos.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingsTest {
  @Test
  fun halfRoundTrip() {
    for (v in listOf(0f, 1f, -1f, 0.5f, 0.1f, -0.333f, 65504f, 1e-5f, -2.5e-7f)) {
      val back = Embeddings.toFloat(Embeddings.toHalf(v))
      val tol = maxOf(Math.abs(v) * 1e-3f, 6e-8f)
      assertEquals("value $v", v, back, tol)
    }
    assertEquals(Float.POSITIVE_INFINITY, Embeddings.toFloat(Embeddings.toHalf(1e6f)))
  }

  @Test
  fun encodeDecode() {
    val v = FloatArray(64) { (it - 32) / 40f }
    val back = Embeddings.decode(Embeddings.encode(v))
    assertEquals(64, back.size)
    for (i in v.indices) assertEquals(v[i], back[i], 1e-3f)
  }

  @Test
  fun knownHalfBits() {
    // Matches Python struct.pack("<e", 1.0) == b"\x00\x3c"
    assertEquals(0x3c00.toShort(), Embeddings.toHalf(1f))
    assertEquals(0xc000.toShort(), Embeddings.toHalf(-2f))
  }

  @Test
  fun cosine() {
    assertEquals(1f, Embeddings.cosine(floatArrayOf(1f, 0f), floatArrayOf(2f, 0f)), 1e-6f)
    assertEquals(0f, Embeddings.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 3f)), 1e-6f)
  }
}

class MatcherTest {
  private fun v(vararg x: Float) = floatArrayOf(*x)

  private val kitchen = LampRefs("k", "Keuken", "keuken", on = listOf(v(1f, 0f, 0f)), off = listOf(v(0.9f, 0.1f, 0f)))
  private val bureau = LampRefs("b", "Bureau", "bureau", on = listOf(v(1f, 0f, 0f)), off = emptyList())
  private val hall = LampRefs("h", "Hal", "hal", on = listOf(v(0f, 1f, 0f)), off = emptyList())

  @Test
  fun identicalLampsNeedRoom() {
    val frame = listOf(v(1f, 0.02f, 0f))
    val noRoom = Matcher.match(frame, listOf(kitchen, bureau, hall), room = null)
    assertTrue(noRoom is MatchResult.NoMatch)
    assertEquals("ambiguous", (noRoom as MatchResult.NoMatch).reason)

    val inBureau = Matcher.match(frame, listOf(kitchen, bureau, hall), room = "bureau")
    assertTrue(inBureau is MatchResult.Match)
    assertEquals("b", (inBureau as MatchResult.Match).best.lampId)
  }

  @Test
  fun distinctLampWithoutRoom() {
    val result = Matcher.match(listOf(v(0.05f, 1f, 0f)), listOf(kitchen, hall), room = null)
    assertTrue(result is MatchResult.Match)
    assertEquals("h", (result as MatchResult.Match).best.lampId)
  }

  @Test
  fun lowScore() {
    val result = Matcher.match(listOf(v(0f, 0f, 1f)), listOf(kitchen, hall), room = null)
    assertEquals("low_score", (result as MatchResult.NoMatch).reason)
  }

  @Test
  fun offStateReported() {
    val k = kitchen.copy(on = listOf(v(0f, 1f, 0f)))
    val result = Matcher.match(listOf(v(0.9f, 0.1f, 0f)), listOf(k), room = "keuken") as MatchResult.Match
    assertEquals("off", result.best.litState)
  }

  @Test
  fun noLampsInRoomButArealess() {
    val loose = hall.copy(areaId = null)
    val result = Matcher.match(listOf(v(0f, 1f, 0f)), listOf(kitchen, loose), room = "garage")
    assertTrue(result is MatchResult.Match)
  }

  @Test
  fun noLamps() {
    assertEquals("no_lamps", (Matcher.match(listOf(v(1f)), emptyList(), null) as MatchResult.NoMatch).reason)
  }

  @Test
  fun closestOther() {
    val (other, score) = Matcher.closestOther(kitchen, listOf(kitchen, bureau, hall.copy(areaId = "keuken")))!!
    assertEquals("h", other.lampId)
    assertTrue(score < 0.2f)
  }
}

class GrammarTest {
  @Test
  fun english() {
    assertEquals(Command(Action.ON, Lang.EN), Grammar.parse("Turn this light on."))
    assertEquals(Command(Action.OFF, Lang.EN), Grammar.parse("light off"))
    assertEquals(Command(Action.ON, Lang.EN), Grammar.parse("lamp on please"))
    assertEquals(Command(Action.TOGGLE, Lang.EN), Grammar.parse("switch this light"))
    assertEquals(Command(Action.TOGGLE, Lang.EN), Grammar.parse("toggle"))
  }

  @Test
  fun dutch() {
    assertEquals(Command(Action.ON, Lang.NL), Grammar.parse("Zet dit licht aan"))
    assertEquals(Command(Action.OFF, Lang.NL), Grammar.parse("lamp uit"))
    assertEquals(Command(Action.OFF, Lang.NL), Grammar.parse("doe de lamp uit"))
    assertEquals(Command(Action.TOGGLE, Lang.NL), Grammar.parse("schakel dit licht"))
  }

  @Test
  fun englishMishearingOfDutch() {
    assertEquals(Action.ON, Grammar.parse("Set this light on.")?.action)
    assertEquals(Action.ON, Grammar.parse("set it light on")?.action)
    assertEquals(Action.OFF, Grammar.parse("Set the light off")?.action)
    assertNull(Grammar.parse("Set."))
  }

  @Test
  fun rejects() {
    assertNull(Grammar.parse(""))
    assertNull(Grammar.parse("what is the weather today"))
    assertNull(Grammar.parse("on off"))
    assertNull(Grammar.parse("turn the music in the kitchen on"))
  }

  @Test
  fun replies() {
    assertEquals("Bureau aan", Grammar.reply("Bureau", Action.ON, Lang.NL, "on"))
    assertEquals("Bureau light off", Grammar.reply("Bureau light", Action.TOGGLE, Lang.EN, "off"))
  }
}
