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
}
