package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("SAIM", appName)
  }

  @Test
  fun `voicePrintManager classifies enrolled owner vs guest speaker`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val mgr = com.example.voice.VoicePrintManager(context)
    val sr = com.example.voice.VoicePrintEngine.SAMPLE_RATE
    fun synth(f0: Double, highBoost: Double): ShortArray = ShortArray(sr / 2) { i ->
      val t = i.toDouble() / sr
      val v = kotlin.math.sin(2.0 * kotlin.math.PI * f0 * t) * 0.55 +
        kotlin.math.sin(2.0 * kotlin.math.PI * (f0 * 5.0) * t) * highBoost
      (v * 11000.0).toInt().coerceIn(-32000, 32000).toShort()
    }

    val ownerPcm = synth(115.0, 0.05)
    val guestPcm = synth(260.0, 0.60)
    val emb = com.example.voice.VoicePrintEngine.extractEmbedding(ownerPcm)!!
    val json = com.example.voice.VoicePrintEngine.encodeEmbedding(emb.embedding)

    val ownerCheck = mgr.verifyPcm(ownerPcm, json, threshold = 0.80f)
    val guestCheck = mgr.verifyPcm(guestPcm, json, threshold = 0.80f)
    assertEquals(com.example.voice.SpeakerIdentity.OWNER, ownerCheck.identity)
    assertEquals(com.example.voice.SpeakerIdentity.GUEST, guestCheck.identity)

    val store = com.example.data.JarvisConfigStore(context)
    val router = com.example.ai.AiRouter(store)
    val guestPrompt = router.buildPersonaPrompt(
      com.example.data.JarvisRuntimeConfig(customSpeakingPrompt = "Always call me Boss"),
      isGuestSpeaker = true
    )
    assert(guestPrompt.contains("APPROVED GUEST"))
    assert(!guestPrompt.contains("Always call me Boss"))
  }

  @Test
  fun `saimEyesRenderer renders bouncing mascot intro and asymmetric thinking question transitions`() {
    val renderer = com.example.orb.SaimEyesRenderer()
    val bmp = android.graphics.Bitmap.createBitmap(320, 320, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)

    // Exercise all 7 phases of Video-1 intro (0.0s .. 2.45s)
    val wakeSnap = com.example.orb.OrbSnapshot(
      runState = com.example.orb.JarvisRunState.WAKE,
      situation = com.example.orb.SituationMood.WAKE,
      wakeSequenceId = 2L
    )
    for (step in 0..25) {
      val t = step * 0.10f
      renderer.draw(canvas, 320f, 320f, t, wakeSnap, audioLevel = 0.3f, isOverlay = false)
      if (t >= 2.15f) {
        // Inner background near top-left of the square should remain dark, never flood white
        val cornerPx = bmp.getPixel(56, 56)
        val r = android.graphics.Color.red(cornerPx)
        val g = android.graphics.Color.green(cornerPx)
        val b = android.graphics.Color.blue(cornerPx)
        org.junit.Assert.assertTrue(
          "Expected dark corner pixel at t=$t, got ARGB=0x${Integer.toHexString(cornerPx)} (r=$r,g=$g,b=$b)",
          r < 48 && g < 48 && b < 48
        )
      }
    }

    // Exercise smooth transitions between top visuals and eye poses
    val states = listOf(
      com.example.orb.OrbSnapshot(runState = com.example.orb.JarvisRunState.LISTENING, situation = com.example.orb.SituationMood.LISTENING, wakeSequenceId = 2L),
      com.example.orb.OrbSnapshot(runState = com.example.orb.JarvisRunState.THINKING, situation = com.example.orb.SituationMood.THINKING, wakeSequenceId = 2L),
      com.example.orb.OrbSnapshot(runState = com.example.orb.JarvisRunState.SPEAKING, situation = com.example.orb.SituationMood.MUSIC, wakeSequenceId = 2L),
      com.example.orb.OrbSnapshot(runState = com.example.orb.JarvisRunState.IDLE, situation = com.example.orb.SituationMood.SUCCESS, wakeSequenceId = 2L)
    )
    var t = 2.60f
    for (snap in states) {
      for (f in 0..10) {
        t += 0.03f
        renderer.draw(canvas, 320f, 320f, t, snap, audioLevel = 0.6f, isOverlay = true)
      }
    }
    val finalPx = bmp.getPixel(56, 56)
    org.junit.Assert.assertTrue(
      "Expected dark corner pixel at end, got ARGB=0x${Integer.toHexString(finalPx)}",
      android.graphics.Color.red(finalPx) < 48
    )
    bmp.recycle()
  }
}
