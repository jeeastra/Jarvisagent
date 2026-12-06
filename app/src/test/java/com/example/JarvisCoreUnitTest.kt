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
    fun situationMood_resolvesExpressionsAndDomainsAccurately() {
        assertEquals(SituationMood.EXCITED, OrbStateBus.resolveSituationMood("Wah mubarak ho yaar!"))
        assertEquals(SituationMood.EMPATHETIC, OrbStateBus.resolveSituationMood("Aaj bahut thak gaya hoon, tension hai"))
        assertEquals(SituationMood.YOUTUBE, OrbStateBus.resolveSituationMood("YouTube channel ke views check karo"))
        assertEquals(SituationMood.WEATHER, OrbStateBus.resolveSituationMood("Aaj mausam kaisa hai?"))
        assertEquals(SituationMood.CODE, OrbStateBus.resolveSituationMood("Kotlin function me bug debug karo"))
        assertEquals(SituationMood.SHOCKED, OrbStateBus.resolveSituationMood("Ye build crash aur fail ho gaya"))
        assertEquals(SituationMood.FINANCE, OrbStateBus.resolveSituationMood("Aaj bank me kitna paisa kharcha hua"))
        assertEquals(SituationMood.GRATEFUL, OrbStateBus.resolveSituationMood("Thanks yaar shukriya"))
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

    @Test
    fun trainMode_parsesOnOffAndNormalCommands() {
        val start = TaskTrainingManager.parseTrainingVoiceCommand("Jarvis train mode on", isCurrentlyRecording = false)
        assertNotNull(start)
        assertTrue(start!!.first)

        val startWithHint = TaskTrainingManager.parseTrainingVoiceCommand("train mode on instagram reels", isCurrentlyRecording = false)
        assertNotNull(startWithHint)
        assertTrue(startWithHint!!.first)
        assertEquals("instagram reels", startWithHint.second)

        val stopOff = TaskTrainingManager.parseTrainingVoiceCommand("train mode off", isCurrentlyRecording = true)
        assertNotNull(stopOff)
        assertEquals(false, stopOff!!.first)

        val stopNormal = TaskTrainingManager.parseTrainingVoiceCommand("wapas normal mode", isCurrentlyRecording = true)
        assertNotNull(stopNormal)
        assertEquals(false, stopNormal!!.first)
    }

    @Test
    fun speakingStyle_parsesLocalBhashaAndResetCommands() {
        val bhojpuri = com.example.ai.FastIntentRouter.parseSpeakingStyleVoiceCommand("Jarvis Bhojpuri me bolo")
        assertNotNull(bhojpuri)
        assertEquals(com.example.ai.SpeakingStylePreset.BHOJPURI.key, bhojpuri!!.presetKey)
        assertEquals(false, bhojpuri.isReset)

        val custom = com.example.ai.FastIntentRouter.parseSpeakingStyleVoiceCommand("Meri local bhasha seekho: hamesha 'Ghani khamma' bolna")
        assertNotNull(custom)
        assertEquals(com.example.ai.SpeakingStylePreset.CUSTOM_LOCAL.key, custom!!.presetKey)
        assertTrue(custom.customRule.contains("Ghani khamma"))

        val reset = com.example.ai.FastIntentRouter.parseSpeakingStyleVoiceCommand("Normal Hinglish me bolo")
        assertNotNull(reset)
        assertTrue(reset!!.isReset)
        assertEquals(com.example.ai.SpeakingStylePreset.HINGLISH_NATURAL.key, reset.presetKey)
    }

    @Test
    fun quickGreeting_matchesDevanagariAndEnglishGreetings() {
        assertTrue(com.example.ai.FastIntentRouter.isQuickGreeting("हेलो"))
        assertTrue(com.example.ai.FastIntentRouter.isQuickGreeting("नमस्ते!"))
        assertTrue(com.example.ai.FastIntentRouter.isQuickGreeting("Hello"))
        assertTrue(com.example.ai.FastIntentRouter.isQuickGreeting("कैसे हो?"))
        assertTrue(!com.example.ai.FastIntentRouter.isQuickGreeting("YouTube video banao"))
    }

    @Test
    fun wakeWord_matchesExactAndPhoneticVariants() {
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("saim", "saim"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("hey sam what time is it", "saim"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("syam suno", "saim"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("hey saaim open youtube", "saim"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("jarvis", "jarvis"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("hey jarvis what is time", "jarvis"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("jervis", "jarvis"))
        assertTrue(!com.example.voice.VoiceInputManager.matchesWakeWord("open youtube now", "saim"))
        assertTrue(com.example.voice.VoiceInputManager.matchesWakeWord("ok alpha start", "alpha"))
    }

    @Test
    fun cleanAiReplyText_stripsJsonBracketsArrowsAndPromptHeaders() {
        val leakedJson = """--- SAIM: User said hi ---
            SAIM: {"say":"Haan bhai -> sab {ready} hai [ok]!","mood":"HAPPY"}"""
        val cleaned = com.example.ai.AiRouter.cleanAiReplyText(leakedJson)
        assertTrue(!cleaned.contains("{"))
        assertTrue(!cleaned.contains("}"))
        assertTrue(!cleaned.contains("["))
        assertTrue(!cleaned.contains("->"))
        assertTrue(!cleaned.contains("SAIM:"))
        assertEquals("Haan bhai sab ready hai ok!", cleaned)
    }

    @Test
    fun limitsLanguageAndTodo_voiceParsersWorkCorrectly() {
        val daily = com.example.ai.FastIntentRouter.parseLimitsVoiceCommand("Daily limit 2 ghante kar do")
        assertNotNull(daily)
        assertEquals(120, daily!!.dailyLimitMin)

        val insta = com.example.ai.FastIntentRouter.parseLimitsVoiceCommand("Insta limit 30 minute")
        assertNotNull(insta)
        assertEquals(30, insta!!.instaLimitMin)

        val quiet = com.example.ai.FastIntentRouter.parseLimitsVoiceCommand("Quiet hours 11 se 7 kar do")
        assertNotNull(quiet)
        assertEquals(23, quiet!!.quietStartHour)
        assertEquals(7, quiet.quietEndHour)

        val eng = com.example.ai.FastIntentRouter.parseSpeakingStyleVoiceCommand("English me bolo")
        assertNotNull(eng)
        assertEquals(com.example.ai.SpeakingStylePreset.ENGLISH_NATURAL.key, eng!!.presetKey)

        val rem = com.example.ai.FastIntentRouter.parseTodoOrReminderVoiceCommand("20 minute baad pani peene ka reminder lagao")
        assertTrue(rem is com.example.ai.FastIntentResult.AddVoiceReminder)
        assertEquals(20, (rem as com.example.ai.FastIntentResult.AddVoiceReminder).minutesFromNow)

        val todo = com.example.ai.FastIntentRouter.parseTodoOrReminderVoiceCommand("To-do me jodo kal video upload karna hai")
        assertTrue(todo is com.example.ai.FastIntentResult.AddVoiceTodo)
    }

    @Test
    fun ttsPronunciation_normalizesHinglishAndUnitsCleanly() {
        val normalized = com.example.voice.VoiceOutputManager.normalizeForPronunciation(
            "SAIM battery 85% aur temp 38°C hai, mne kr diya hoon, 5:30 PM baje"
        )
        assertTrue(normalized.contains("सैम"))
        assertTrue(normalized.contains("85 percent"))
        assertTrue(normalized.contains("38 degree celsius"))
        assertTrue(normalized.contains("मैंने कर दिया हूँ"))
        assertTrue(normalized.contains("5 बजकर 30 मिनट P M"))

        val pureEnglish = com.example.voice.VoiceOutputManager.normalizeForPronunciation(
            "Tell me the main date in May at 5:30 PM",
            isEnglishOnly = false
        )
        assertEquals("Tell me the main date in May at 5 बजकर 30 मिनट P M", pureEnglish)

        val englishMode = com.example.voice.VoiceOutputManager.normalizeForPronunciation(
            "SAIM OTP is 4201 at 5:30 PM",
            isEnglishOnly = true
        )
        assertTrue(englishMode.contains("Sam"))
        assertTrue(englishMode.contains("O T P"))
        assertTrue(englishMode.contains("5 30 P M"))
    }

    @Test
    fun continuousListening_allowsFourSilentAttempts() {
        assertEquals(4, com.example.voice.VoiceInputManager.MAX_SILENT_LISTEN_RETRIES)
    }

    @Test
    fun eyePoseAndTopActionVisual_mapCleanlyForStates() {
        val thinkingSnap = com.example.orb.OrbSnapshot(
            runState = com.example.orb.JarvisRunState.THINKING,
            situation = SituationMood.THINKING
        )
        val (thinkEyes, thinkTop) = OrbStateBus.resolveVisualStyle(thinkingSnap)
        assertEquals(com.example.orb.EyePose.THINKING_CURIOUS, thinkEyes)
        assertEquals(com.example.orb.TopActionVisual.THINKING_QUESTION, thinkTop)

        val listeningSnap = com.example.orb.OrbSnapshot(
            runState = com.example.orb.JarvisRunState.LISTENING,
            situation = SituationMood.LISTENING
        )
        val (listenEyes, listenTop) = OrbStateBus.resolveVisualStyle(listeningSnap)
        assertEquals(com.example.orb.EyePose.WIDE_RINGS, listenEyes)
        assertEquals(com.example.orb.TopActionVisual.LISTENING_EQ, listenTop)

        val musicSnap = com.example.orb.OrbSnapshot(
            runState = com.example.orb.JarvisRunState.SPEAKING,
            situation = SituationMood.MUSIC
        )
        val (musicEyes, musicTop) = OrbStateBus.resolveVisualStyle(musicSnap)
        assertEquals(com.example.orb.EyePose.HALF_MOON_BOUNCE, musicEyes)
        assertEquals(com.example.orb.TopActionVisual.MUSIC_NOTES, musicTop)

        val initialSeq = OrbStateBus.state.value.wakeSequenceId
        OrbStateBus.setRunState(com.example.orb.JarvisRunState.IDLE)
        OrbStateBus.setRunState(com.example.orb.JarvisRunState.WAKE)
        assertTrue(OrbStateBus.state.value.wakeSequenceId > initialSeq)
    }

    @Test
    fun voicePrintEngine_separatesDistinctSpeakersAndBuffersPcm() {
        fun synthVoice(f0Hz: Double, secondHarmonicWeight: Double, fourthHarmonicWeight: Double): ShortArray {
            val sr = com.example.voice.VoicePrintEngine.SAMPLE_RATE
            val n = sr / 2 // 0.5 sec
            return ShortArray(n) { i ->
                val t = i.toDouble() / sr
                val s = kotlin.math.sin(2.0 * kotlin.math.PI * f0Hz * t) * 0.55 +
                    kotlin.math.sin(2.0 * kotlin.math.PI * (f0Hz * 2.0) * t) * secondHarmonicWeight +
                    kotlin.math.sin(2.0 * kotlin.math.PI * (f0Hz * 4.0) * t) * fourthHarmonicWeight
                (s * 11000.0).toInt().coerceIn(-32000, 32000).toShort()
            }
        }

        val ownerSample1 = synthVoice(118.0, 0.35, 0.08)
        val ownerSample2 = synthVoice(122.0, 0.34, 0.09)
        val strangerSample = synthVoice(255.0, 0.10, 0.55)

        val ownerEmb1 = com.example.voice.VoicePrintEngine.extractEmbedding(ownerSample1)
        val ownerEmb2 = com.example.voice.VoicePrintEngine.extractEmbedding(ownerSample2)
        val strangerEmb = com.example.voice.VoicePrintEngine.extractEmbedding(strangerSample)

        assertNotNull(ownerEmb1)
        assertNotNull(ownerEmb2)
        assertNotNull(strangerEmb)

        val sameSim = com.example.voice.VoicePrintEngine.cosineSimilarity(ownerEmb1!!.embedding, ownerEmb2!!.embedding)
        val diffSim = com.example.voice.VoicePrintEngine.cosineSimilarity(ownerEmb1.embedding, strangerEmb!!.embedding)

        assertTrue("Same speaker similarity ($sameSim) should be >= 0.85", sameSim >= 0.85f)
        assertTrue("Different speaker similarity ($diffSim) should be much lower than same speaker ($sameSim)", diffSim < sameSim - 0.15f)

        val ring = com.example.voice.PcmRingBuffer(capacity = 8)
        ring.write(shortArrayOf(1, 2, 3, 4, 5), 5)
        ring.write(shortArrayOf(6, 7, 8, 9, 10), 5)
        val snap = ring.snapshotLast(5)
        assertEquals(listOf<Short>(6, 7, 8, 9, 10), snap.toList())
    }

    @Test
    fun knownAppResolution_mapsEnglishAndDevanagariAppsAccurately() {
        assertEquals("com.whatsapp", com.example.accessibility.JarvisAccess.resolveKnownPackage("whatsapp"))
        assertEquals("com.whatsapp.w4b", com.example.accessibility.JarvisAccess.resolveKnownPackage("whatsapp business"))
        assertEquals("com.whatsapp", com.example.accessibility.JarvisAccess.resolveKnownPackage("व्हाट्सएप"))
        assertEquals("com.pinterest", com.example.accessibility.JarvisAccess.resolveKnownPackage("pinterest"))
        assertEquals("com.pinterest", com.example.accessibility.JarvisAccess.resolveKnownPackage("पिनटेरेस्ट"))
        assertEquals("com.instagram.android", com.example.accessibility.JarvisAccess.resolveKnownPackage("इंस्टाग्राम"))
        assertEquals("com.google.android.youtube", com.example.accessibility.JarvisAccess.resolveKnownPackage("यूट्यूब"))
    }

    @Test
    fun stopWord_matchesConfiguredAndNaturalPhrasesWithoutStealingMediaCommands() {
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("stop", "stop"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("saim stop", "stop"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("sunna band karo", "stop"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("so jao", "stop"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("स्टॉप", "stop"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("freeze", "freeze"))
        assertTrue(com.example.voice.VoiceInputManager.matchesStopWord("saim freeze", "freeze"))
        assertTrue(!com.example.voice.VoiceInputManager.matchesStopWord("gaana band karo", "stop"))
        assertTrue(!com.example.voice.VoiceInputManager.matchesStopWord("gane chalao", "stop"))
    }

    @Test
    fun musicAndNotifications_parseHindiAndHinglishQueriesAccurately() {
        val playGeneric = com.example.ai.FastIntentRouter.parseMusicCommand("gane chalao")
        assertTrue(playGeneric is com.example.ai.FastIntentRouter.MusicVoiceCommand.Play)
        assertEquals("", (playGeneric as com.example.ai.FastIntentRouter.MusicVoiceCommand.Play).query)

        val playSpecific = com.example.ai.FastIntentRouter.parseMusicCommand("Kesariya gaana chalao")
        assertTrue(playSpecific is com.example.ai.FastIntentRouter.MusicVoiceCommand.Play)
        assertEquals("Kesariya", (playSpecific as com.example.ai.FastIntentRouter.MusicVoiceCommand.Play).query)

        val playDevanagari = com.example.ai.FastIntentRouter.parseMusicCommand("गाने चलाओ")
        assertTrue(playDevanagari is com.example.ai.FastIntentRouter.MusicVoiceCommand.Play)

        val nextSong = com.example.ai.FastIntentRouter.parseMusicCommand("agla gaana")
        assertTrue(nextSong is com.example.ai.FastIntentRouter.MusicVoiceCommand.Next)

        val pauseSong = com.example.ai.FastIntentRouter.parseMusicCommand("gaana roko")
        assertTrue(pauseSong is com.example.ai.FastIntentRouter.MusicVoiceCommand.Pause)

        assertTrue(com.example.ai.FastIntentRouter.isNotificationReadQuery("notification padh ke batao"))
        assertTrue(com.example.ai.FastIntentRouter.isNotificationReadQuery("mere notifications sunao"))
        assertTrue(com.example.ai.FastIntentRouter.isNotificationReadQuery("नोटिफिकेशन पढ़ के बताओ"))
        assertTrue(!com.example.ai.FastIntentRouter.isNotificationReadQuery("notification panel"))
    }

    @Test
    fun creatureActionsAndHands_triggerOnlyForSpecificRequestsAndHideNormally() {
        val bounce = com.example.ai.FastIntentRouter.parseCreatureActionCommand("bounce hoke dikhao")
        assertNotNull(bounce)
        assertEquals(com.example.orb.CreatureMotion.BOUNCE, bounce!!.motion)
        assertEquals(com.example.orb.HandGesture.CELEBRATE_UP, bounce.gesture)

        val numThree = com.example.ai.FastIntentRouter.parseCreatureActionCommand("3 ungli dikhao")
        assertNotNull(numThree)
        assertEquals(com.example.orb.HandGesture.NUMBER_COUNT, numThree!!.gesture)
        assertEquals(3, numThree.number)

        val numFiveWord = com.example.ai.FastIntentRouter.parseCreatureActionCommand("paanch dikhao")
        assertNotNull(numFiveWord)
        assertEquals(com.example.orb.HandGesture.NUMBER_COUNT, numFiveWord!!.gesture)
        assertEquals(5, numFiveWord.number)

        val laugh = com.example.ai.FastIntentRouter.parseCreatureActionCommand("has ke dikhao")
        assertNotNull(laugh)
        assertEquals(SituationMood.JOY_LAUGH, laugh!!.mood)

        // Timers must not hijack number display
        val timer = com.example.ai.FastIntentRouter.parseCreatureActionCommand("5 minute ka timer dikhao")
        assertEquals(null, timer)

        // Normal states keep EMO hands hidden
        OrbStateBus.setRunState(com.example.orb.JarvisRunState.IDLE)
        assertEquals(com.example.orb.HandGesture.NONE, OrbStateBus.state.value.handGesture)
        OrbStateBus.setRunState(com.example.orb.JarvisRunState.LISTENING)
        assertEquals(com.example.orb.HandGesture.NONE, OrbStateBus.state.value.handGesture)
        OrbStateBus.setSituation(SituationMood.HAPPY)
        assertEquals(com.example.orb.HandGesture.NONE, OrbStateBus.state.value.handGesture)

        // Triggering number action activates EMO hands
        OrbStateBus.triggerCreatureAction(
            mood = SituationMood.COOL,
            gesture = com.example.orb.HandGesture.NUMBER_COUNT,
            number = 4,
            motion = com.example.orb.CreatureMotion.NONE
        )
        assertEquals(com.example.orb.HandGesture.NUMBER_COUNT, OrbStateBus.state.value.handGesture)
        assertEquals(4, OrbStateBus.state.value.handNumber)
    }

    @Test
    fun learnedRule_parsesOutputAndBehaviorRulesWithoutDomainHardcoding() {
        // Teaching output format must be recognized as TeachLearnedRule & NOT misrouted as NotificationReadQuery
        val notifRule = "notification puri nahi bolni, kewal app ka nam batana hai"
        val parsedNotifRule = com.example.ai.FastIntentRouter.parseLearnedRuleCommand(notifRule)
        assertTrue(parsedNotifRule is com.example.ai.FastIntentResult.TeachLearnedRule)
        assertTrue(!com.example.ai.FastIntentRouter.isNotificationReadQuery(notifRule))

        val shortRule = com.example.ai.FastIntentRouter.parseLearnedRuleCommand("ab se jawab chhota diya karo")
        assertTrue(shortRule is com.example.ai.FastIntentResult.TeachLearnedRule)

        val calRule = com.example.ai.FastIntentRouter.parseLearnedRuleCommand("calendar me sirf time batana, description mat bolna")
        assertTrue(calRule is com.example.ai.FastIntentResult.TeachLearnedRule)

        val listRules = com.example.ai.FastIntentRouter.parseLearnedRuleCommand("mere rules batao")
        assertTrue(listRules is com.example.ai.FastIntentResult.ListLearnedRules)

        val clearRules = com.example.ai.FastIntentRouter.parseLearnedRuleCommand("saare rules hatao")
        assertTrue(clearRules is com.example.ai.FastIntentResult.ClearLearnedRules)

        // Normal execution commands must NOT be misclassified as learned rules
        assertEquals(null, com.example.ai.FastIntentRouter.parseLearnedRuleCommand("mere notifications padh ke batao"))
        assertEquals(null, com.example.ai.FastIntentRouter.parseLearnedRuleCommand("alarm 7 baje lagao"))
        assertEquals(null, com.example.ai.FastIntentRouter.parseLearnedRuleCommand("whatsapp kholo aur amit ko hi bhejo"))
    }

    @Test
    fun phoneAgent_detectsDirectAndPingPongLoops() {
        val pingPongHistory = listOf(
            com.example.automation.AgentStepRecord("tap", "tap:search", hashBefore = 100, hashAfter = 200, succeeded = true),
            com.example.automation.AgentStepRecord("back", "back", hashBefore = 200, hashAfter = 100, succeeded = true),
            com.example.automation.AgentStepRecord("tap", "tap:search", hashBefore = 100, hashAfter = 200, succeeded = true)
        )
        val caughtPingPong = com.example.automation.PhoneAgentLoop.detectLoopCycle(
            history = pingPongHistory,
            candidateAction = "back",
            candidateTargetKey = "back",
            currentHash = 200
        )
        assertNotNull(caughtPingPong)

        // Forward progression across new screens even with matching button label must NOT false-trigger loop halt
        val forwardSameLabel = listOf(
            com.example.automation.AgentStepRecord("tap", "tap:next", hashBefore = 100, hashAfter = 200, succeeded = true),
            com.example.automation.AgentStepRecord("tap", "tap:confirm", hashBefore = 200, hashAfter = 300, succeeded = true),
            com.example.automation.AgentStepRecord("tap", "tap:next", hashBefore = 300, hashAfter = 400, succeeded = true)
        )
        assertEquals(
            null,
            com.example.automation.PhoneAgentLoop.detectLoopCycle(
                history = forwardSameLabel,
                candidateAction = "tap",
                candidateTargetKey = "tap:confirm",
                currentHash = 400
            )
        )
    }

    @Test
    fun wakeListeningToggle_and_screenNodeFlags_workCorrectly() {
        val wakeOff = com.example.ai.FastIntentRouter.parseWakeListeningToggle("wake band karo")
        assertTrue(wakeOff != null && !wakeOff.enabled)

        val wakeWordOff = com.example.ai.FastIntentRouter.parseWakeListeningToggle("wake word off")
        assertTrue(wakeWordOff != null && !wakeWordOff.enabled)

        val wakeOn = com.example.ai.FastIntentRouter.parseWakeListeningToggle("wake word chalu karo")
        assertTrue(wakeOn != null && wakeOn.enabled)

        // Changing wake word name must NOT be treated as wake ON/OFF toggle
        assertEquals(null, com.example.ai.FastIntentRouter.parseWakeListeningToggle("wake word alpha"))

        val state = com.example.accessibility.LiveScreenState(
            packageName = "com.android.settings",
            appLabel = "Settings",
            nodes = listOf(
                com.example.accessibility.ScreenNodeSnapshot(
                    index = 0,
                    viewId = "switch_widget",
                    label = "Wi-Fi",
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    centerX = 900,
                    centerY = 300,
                    normX = 0.9f,
                    normY = 0.2f,
                    checkable = true,
                    checked = true
                )
            )
        )
        val rendered = state.toPromptTree()
        assertTrue(rendered.contains("chk=ON"))
        assertTrue(rendered.contains("Wi-Fi"))
    }

    @Test
    fun bundledSecretSanitizer_filtersPlaceholdersAndPreservesRealKeys() {
        assertEquals("", com.example.data.JarvisConfigStore.sanitizeBundledSecret(""))
        assertEquals("", com.example.data.JarvisConfigStore.sanitizeBundledSecret("   "))
        assertEquals("", com.example.data.JarvisConfigStore.sanitizeBundledSecret("YOUR_ELEVENLABS_API_KEY_DEFAULT_VALUE"))
        assertEquals("", com.example.data.JarvisConfigStore.sanitizeBundledSecret("SOME_CUSTOM_DEFAULT_VALUE"))
        assertEquals("gsk_real_key_123", com.example.data.JarvisConfigStore.sanitizeBundledSecret("  gsk_real_key_123  "))

        val bundled = "gsk_bundled_1"
        val sig = com.example.data.JarvisConfigStore.bundledSignature(bundled)
        // Fresh or never-cleared blank falls back to bundled key
        assertEquals(bundled, com.example.data.JarvisConfigStore.resolveSecretValue(null, null, bundled))
        assertEquals(bundled, com.example.data.JarvisConfigStore.resolveSecretValue("", null, bundled))
        // Edited custom key overrides bundled key
        assertEquals("gsk_custom_2", com.example.data.JarvisConfigStore.resolveSecretValue("gsk_custom_2", null, bundled))
        // Explicitly removed bundled key stays removed
        assertEquals("", com.example.data.JarvisConfigStore.resolveSecretValue("", sig, bundled))
        // Updated bundled key in a newer build activates automatically
        assertEquals("gsk_bundled_new", com.example.data.JarvisConfigStore.resolveSecretValue("", sig, "gsk_bundled_new"))
    }

    @Test
    fun voskModelMirrors_and_directoryDetection_workCorrectly() {
        assertTrue(com.example.voice.VoiceInputManager.VOSK_MODEL_URLS.size >= 2)
        assertTrue(com.example.voice.VoiceInputManager.VOSK_MODEL_URLS.all { it.startsWith("https://") })

        val tempRoot = java.nio.file.Files.createTempDirectory("vosk_test_").toFile()
        try {
            // Empty dir should return null
            assertEquals(null, com.example.voice.VoiceInputManager.findValidVoskModelDir(tempRoot))

            // Nested model dir should be found
            val nested = java.io.File(tempRoot, com.example.voice.VoiceInputManager.VOSK_MODEL_DIR_NAME)
            java.io.File(nested, "conf").mkdirs()
            java.io.File(nested, "am").mkdirs()
            java.io.File(nested, "conf/mfcc.conf").writeText("# ok")
            // Missing final.mdl -> still invalid
            assertEquals(null, com.example.voice.VoiceInputManager.findValidVoskModelDir(tempRoot))

            java.io.File(nested, "am/final.mdl").writeText("mdl")
            val found = com.example.voice.VoiceInputManager.findValidVoskModelDir(tempRoot)
            assertNotNull(found)
            assertEquals(nested.canonicalPath, found!!.canonicalPath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
