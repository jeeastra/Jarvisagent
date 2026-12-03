package com.example

import com.example.automation.TaskTrainingManager
import com.example.data.TrainedTaskEntity
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisCoreUnitTest {

    @Test
    fun situationEmoji_resolvesExpressionsAndDomainsAccurately() {
        assertEquals(SituationMood.EXCITED, OrbStateBus.resolveEmojiForTextSituation("Wah mubarak ho yaar!"))
        assertEquals(SituationMood.EMPATHETIC, OrbStateBus.resolveEmojiForTextSituation("Aaj bahut thak gaya hoon, tension hai"))
        assertEquals(SituationMood.YOUTUBE, OrbStateBus.resolveEmojiForTextSituation("YouTube channel ke views check karo"))
        assertEquals(SituationMood.WEATHER, OrbStateBus.resolveEmojiForTextSituation("Aaj mausam kaisa hai?"))
        assertEquals(SituationMood.CODE, OrbStateBus.resolveEmojiForTextSituation("Kotlin function me bug debug karo"))
        assertEquals(SituationMood.SHOCKED, OrbStateBus.resolveEmojiForTextSituation("Ye build crash aur fail ho gaya"))
        assertEquals(SituationMood.FINANCE, OrbStateBus.resolveEmojiForTextSituation("Aaj bank me kitna paisa kharcha hua"))
        assertEquals(SituationMood.GRATEFUL, OrbStateBus.resolveEmojiForTextSituation("Thanks yaar shukriya"))
    }

    @Test
    fun situationMood_hasAtLeast60DistinctEmojis() {
        val uniqueEmojis = SituationMood.entries
            .map { it.primaryEmoji }
            .filter { it.isNotBlank() }
            .distinct()
        assertTrue(
            "Expected >= 60 unique emojis in SituationMood, found ${uniqueEmojis.size}",
            uniqueEmojis.size >= 60
        )
    }

    @Test
    fun taskTraining_matchesVoiceTriggerFast() {
        val task = TrainedTaskEntity(
            id = 1L,
            name = "Insta Reels",
            triggerPhrases = "reels chalao, insta reels kholo",
            targetPackage = "com.instagram.android",
            targetAppLabel = "Instagram",
            stepsJson = "[]"
        )
        val matched = TaskTrainingManager.findMatchingTask("Jarvis reels chalao", listOf(task))
        assertNotNull(matched)
        assertTrue(matched?.id == 1L)
    }
}
