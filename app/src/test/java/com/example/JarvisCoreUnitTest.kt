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

    @Test
    fun appControlRegistry_classifiesAndGatesAppsByCheckboxAndCategory() {
        val waCat = com.example.automation.AppControlRegistry.classifyApp("com.whatsapp", "WhatsApp")
        assertEquals(com.example.automation.AppControlCategory.MESSAGING, waCat)

        val unknownVideo = com.example.automation.AppControlRegistry.classifyApp("com.custom.streamer", "My Video Player")
        assertEquals(com.example.automation.AppControlCategory.VIDEO, unknownVideo)

        val unknownPay = com.example.automation.AppControlRegistry.classifyApp("com.local.bankapp", "Smart Bank")
        assertEquals(com.example.automation.AppControlCategory.FINANCE_PAY, unknownPay)

        val cfg = com.example.data.JarvisRuntimeConfig(
            allowedControlCategories = setOf(com.example.automation.AppControlCategory.MESSAGING.key),
            allowedControlPackages = setOf("com.custom.streamer"),
            blockedControlPackages = setOf("org.telegram.messenger")
        )
        assertTrue(
            com.example.automation.AppControlRegistry.isPackageAllowed(
                "com.whatsapp",
                com.example.automation.AppControlCategory.MESSAGING,
                cfg
            )
        )
        // Blocked per-app package overrides universal allowance
        assertTrue(
            !com.example.automation.AppControlRegistry.isPackageAllowed(
                "org.telegram.messenger",
                com.example.automation.AppControlCategory.MESSAGING,
                cfg
            )
        )
        // Universal compatibility: any arbitrary app/category is allowed without checkboxes
        assertTrue(
            com.example.automation.AppControlRegistry.isPackageAllowed(
                "com.any.unknown.app",
                com.example.automation.AppControlCategory.SHOPPING_FOOD,
                com.example.data.JarvisRuntimeConfig(
                    allowedControlCategories = emptySet(),
                    allowedControlPackages = emptySet()
                )
            )
        )
        // Self & neutral system packages remain allowed
        assertTrue(
            com.example.automation.AppControlRegistry.isPackageAllowed(
                "com.example",
                com.example.automation.AppControlCategory.OTHER,
                cfg,
                selfPackageName = "com.example"
            )
        )

        val playbook = com.example.automation.AppControlRegistry.buildAgentPlaybookPrompt(
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            category = com.example.automation.AppControlCategory.MESSAGING
        )
        assertTrue(playbook.contains("WhatsApp Playbook"))
        assertTrue(playbook.contains("App-Type Guide"))
        assertEquals(
            setOf("com.whatsapp", "com.spotify.music"),
            com.example.data.JarvisConfigStore.decodeCsvSet(" com.whatsapp , , com.spotify.music ")
        )
    }

    @Test
    fun unreadMessageAndGestureModeIntents_parseAccurately() {
        assertEquals("whatsapp", com.example.ai.FastIntentRouter.parseUnreadMessagesQuery("whatsapp pe unread messages padho"))
        assertEquals("", com.example.ai.FastIntentRouter.parseUnreadMessagesQuery("mere unread messages batao"))
        assertEquals(null, com.example.ai.FastIntentRouter.parseUnreadMessagesQuery("whatsapp pe amit ko message bhejo"))

        val onEn = com.example.ai.FastIntentRouter.parseGestureModeToggle("Enable Gesture Mode")
        assertTrue(onEn != null && onEn.enabled)
        val offEn = com.example.ai.FastIntentRouter.parseGestureModeToggle("Disable Gesture Mode")
        assertTrue(offEn != null && !offEn.enabled)
        val onHi = com.example.ai.FastIntentRouter.parseGestureModeToggle("hand gesture chalu karo")
        assertTrue(onHi != null && onHi.enabled)
        val offHi = com.example.ai.FastIntentRouter.parseGestureModeToggle("gesture band karo")
        assertTrue(offHi != null && !offHi.enabled)
    }

    @Test
    fun handGestureStateMachine_recognizesAllGesturesAndEnforcesCooldown() {
        val sm = com.example.gesture.HandGestureStateMachine()

        // 1. Open Palm held for < 800ms -> null, then >= 800ms -> OpenPalmWake
        val palm = syntheticOpenPalmLandmarks()
        val p1 = sm.processLandmarks(palm, nowMs = 100L)
        assertTrue(p1.first && p1.second == null)
        val p2 = sm.processLandmarks(palm, nowMs = 899L)
        assertEquals(null, p2.second)
        val p3 = sm.processLandmarks(palm, nowMs = 950L)
        assertEquals(com.example.gesture.TouchlessGestureAction.OpenPalmWake, p3.second)

        // Cooldown of 1200ms (until 2150ms) blocks immediate Closed Fist
        val fist = syntheticClosedFistLandmarks()
        val duringCooldown = sm.processLandmarks(fist, nowMs = 1800L)
        assertTrue(duringCooldown.first && duringCooldown.second == null)

        // 2. Closed Fist held 800ms after cooldown -> ClosedFistSleepHome
        assertEquals(null, sm.processLandmarks(fist, nowMs = 2200L).second)
        val fistFired = sm.processLandmarks(fist, nowMs = 3050L)
        assertEquals(com.example.gesture.TouchlessGestureAction.ClosedFistSleepHome, fistFired.second)

        // 3. Swipe Left & Swipe Right within 400ms
        val swipeStart = syntheticPointingLandmarks(indexTipX = 0.72f, indexTipY = 0.30f)
        val swipeLeftEnd = syntheticPointingLandmarks(indexTipX = 0.42f, indexTipY = 0.30f)
        assertEquals(null, sm.processLandmarks(swipeStart, nowMs = 5000L).second)
        val leftFired = sm.processLandmarks(swipeLeftEnd, nowMs = 5250L)
        assertEquals(com.example.gesture.TouchlessGestureAction.SwipeLeftBack, leftFired.second)

        val swipeRightStart = syntheticPointingLandmarks(indexTipX = 0.35f, indexTipY = 0.30f)
        val swipeRightEnd = syntheticPointingLandmarks(indexTipX = 0.65f, indexTipY = 0.30f)
        assertEquals(null, sm.processLandmarks(swipeRightStart, nowMs = 7000L).second)
        val rightFired = sm.processLandmarks(swipeRightEnd, nowMs = 7200L)
        assertEquals(com.example.gesture.TouchlessGestureAction.SwipeRightRecents, rightFired.second)

        // 4. Swipe Up & Swipe Down within 400ms
        val swipeUpStart = syntheticPointingLandmarks(indexTipX = 0.50f, indexTipY = 0.45f)
        val swipeUpEnd = syntheticPointingLandmarks(indexTipX = 0.50f, indexTipY = 0.18f)
        assertEquals(null, sm.processLandmarks(swipeUpStart, nowMs = 9000L).second)
        val upFired = sm.processLandmarks(swipeUpEnd, nowMs = 9200L)
        assertEquals(com.example.gesture.TouchlessGestureAction.SwipeUpScroll, upFired.second)

        val swipeDownStart = syntheticPointingLandmarks(indexTipX = 0.50f, indexTipY = 0.22f)
        val swipeDownEnd = syntheticPointingLandmarks(indexTipX = 0.50f, indexTipY = 0.50f)
        assertEquals(null, sm.processLandmarks(swipeDownStart, nowMs = 11000L).second)
        val downFired = sm.processLandmarks(swipeDownEnd, nowMs = 11200L)
        assertEquals(com.example.gesture.TouchlessGestureAction.SwipeDownScroll, downFired.second)

        // 5. Pinch confirmed across 2 frames -> PinchTapOrMedia with mapped cursor
        val pinch = syntheticPinchLandmarks(cursorX = 0.60f, cursorY = 0.40f)
        assertEquals(null, sm.processLandmarks(pinch, nowMs = 13000L).second)
        val pinchFired = sm.processLandmarks(pinch, nowMs = 13080L).second
        assertTrue(pinchFired is com.example.gesture.TouchlessGestureAction.PinchTapOrMedia)
        val tap = pinchFired as com.example.gesture.TouchlessGestureAction.PinchTapOrMedia
        assertTrue(kotlin.math.abs(tap.cursorX - 0.60f) < 0.02f)
        assertTrue(kotlin.math.abs(tap.cursorY - 0.40f) < 0.02f)

        // 6. Natural OK-pinch with middle/ring/pinky curled also registers PinchTapOrMedia
        val curledPinch = syntheticCurledPinchLandmarks(cursorX = 0.42f, cursorY = 0.35f)
        assertEquals(null, sm.processLandmarks(curledPinch, nowMs = 15000L).second)
        val curledFired = sm.processLandmarks(curledPinch, nowMs = 15090L).second
        assertTrue(curledFired is com.example.gesture.TouchlessGestureAction.PinchTapOrMedia)

        // 7. Cursor stream stays decoupled from OrbSnapshot to prevent UI lag
        com.example.orb.OrbStateBus.setGestureModeStatus(enabled = true, handDetected = true)
        val beforeSnap = com.example.orb.OrbStateBus.state.value
        com.example.orb.OrbStateBus.updateGestureCursor(0.33f, 0.44f, isPinching = true)
        assertEquals(beforeSnap, com.example.orb.OrbStateBus.state.value)
        assertEquals(0.33f, com.example.orb.OrbStateBus.cursorState.value.cursorX)
        assertEquals(0.44f, com.example.orb.OrbStateBus.cursorState.value.cursorY)
        assertTrue(com.example.orb.OrbStateBus.cursorState.value.visible)
        assertTrue(com.example.orb.OrbStateBus.cursorState.value.isPinching)
        com.example.orb.OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false)
        com.example.orb.OrbStateBus.updateGestureCursor(0.5f, 0.5f, isPinching = false)
    }

    private fun syntheticCurledPinchLandmarks(cursorX: Float, cursorY: Float): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticClosedFistLandmarks().toMutableList()
        // Index extended forward toward pinch point while middle/ring/pinky remain curled
        lm[5] = com.example.gesture.LandmarkPoint(cursorX - 0.05f, cursorY + 0.16f)
        lm[6] = com.example.gesture.LandmarkPoint(cursorX - 0.03f, cursorY + 0.09f)
        lm[7] = com.example.gesture.LandmarkPoint(cursorX - 0.01f, cursorY + 0.04f)
        lm[8] = com.example.gesture.LandmarkPoint(cursorX + 0.005f, cursorY)
        lm[4] = com.example.gesture.LandmarkPoint(cursorX - 0.005f, cursorY)
        return lm
    }

    private fun syntheticOpenPalmLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = MutableList(21) { com.example.gesture.LandmarkPoint(0.5f, 0.8f) }
        lm[0] = com.example.gesture.LandmarkPoint(0.50f, 0.85f)
        // Thumb (extended outward left)
        lm[1] = com.example.gesture.LandmarkPoint(0.42f, 0.78f)
        lm[2] = com.example.gesture.LandmarkPoint(0.36f, 0.70f)
        lm[3] = com.example.gesture.LandmarkPoint(0.31f, 0.62f)
        lm[4] = com.example.gesture.LandmarkPoint(0.25f, 0.55f)
        // Index
        lm[5] = com.example.gesture.LandmarkPoint(0.42f, 0.62f)
        lm[6] = com.example.gesture.LandmarkPoint(0.41f, 0.48f)
        lm[7] = com.example.gesture.LandmarkPoint(0.40f, 0.36f)
        lm[8] = com.example.gesture.LandmarkPoint(0.40f, 0.25f)
        // Middle
        lm[9] = com.example.gesture.LandmarkPoint(0.50f, 0.60f)
        lm[10] = com.example.gesture.LandmarkPoint(0.50f, 0.45f)
        lm[11] = com.example.gesture.LandmarkPoint(0.50f, 0.32f)
        lm[12] = com.example.gesture.LandmarkPoint(0.50f, 0.20f)
        // Ring
        lm[13] = com.example.gesture.LandmarkPoint(0.58f, 0.62f)
        lm[14] = com.example.gesture.LandmarkPoint(0.59f, 0.48f)
        lm[15] = com.example.gesture.LandmarkPoint(0.60f, 0.36f)
        lm[16] = com.example.gesture.LandmarkPoint(0.61f, 0.25f)
        // Pinky
        lm[17] = com.example.gesture.LandmarkPoint(0.66f, 0.66f)
        lm[18] = com.example.gesture.LandmarkPoint(0.68f, 0.54f)
        lm[19] = com.example.gesture.LandmarkPoint(0.70f, 0.44f)
        lm[20] = com.example.gesture.LandmarkPoint(0.72f, 0.34f)
        return lm
    }

    private fun syntheticClosedFistLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = MutableList(21) { com.example.gesture.LandmarkPoint(0.5f, 0.7f) }
        lm[0] = com.example.gesture.LandmarkPoint(0.50f, 0.85f)
        // Thumb folded inward near index MCP
        lm[1] = com.example.gesture.LandmarkPoint(0.45f, 0.78f)
        lm[2] = com.example.gesture.LandmarkPoint(0.44f, 0.72f)
        lm[3] = com.example.gesture.LandmarkPoint(0.46f, 0.68f)
        lm[4] = com.example.gesture.LandmarkPoint(0.48f, 0.66f)
        // Curled fingers (tip distance <= pip distance)
        lm[5] = com.example.gesture.LandmarkPoint(0.44f, 0.63f)
        lm[6] = com.example.gesture.LandmarkPoint(0.44f, 0.55f)
        lm[7] = com.example.gesture.LandmarkPoint(0.44f, 0.62f)
        lm[8] = com.example.gesture.LandmarkPoint(0.44f, 0.70f)

        lm[9] = com.example.gesture.LandmarkPoint(0.50f, 0.62f)
        lm[10] = com.example.gesture.LandmarkPoint(0.50f, 0.54f)
        lm[11] = com.example.gesture.LandmarkPoint(0.50f, 0.62f)
        lm[12] = com.example.gesture.LandmarkPoint(0.50f, 0.70f)

        lm[13] = com.example.gesture.LandmarkPoint(0.56f, 0.63f)
        lm[14] = com.example.gesture.LandmarkPoint(0.56f, 0.55f)
        lm[15] = com.example.gesture.LandmarkPoint(0.56f, 0.63f)
        lm[16] = com.example.gesture.LandmarkPoint(0.56f, 0.71f)

        lm[17] = com.example.gesture.LandmarkPoint(0.62f, 0.66f)
        lm[18] = com.example.gesture.LandmarkPoint(0.62f, 0.58f)
        lm[19] = com.example.gesture.LandmarkPoint(0.62f, 0.65f)
        lm[20] = com.example.gesture.LandmarkPoint(0.62f, 0.72f)
        return lm
    }

    private fun syntheticPointingLandmarks(indexTipX: Float, indexTipY: Float): List<com.example.gesture.LandmarkPoint> {
        val dx = indexTipX - 0.50f
        val dy = indexTipY - 0.25f
        val lm = syntheticClosedFistLandmarks().map { p ->
            com.example.gesture.LandmarkPoint(p.x + dx, p.y + dy, p.z)
        }.toMutableList()
        lm[5] = com.example.gesture.LandmarkPoint(indexTipX, 0.65f + dy)
        lm[6] = com.example.gesture.LandmarkPoint(indexTipX, 0.50f + dy)
        lm[7] = com.example.gesture.LandmarkPoint(indexTipX, 0.37f + dy)
        lm[8] = com.example.gesture.LandmarkPoint(indexTipX, indexTipY)
        return lm
    }

    private fun syntheticPinchLandmarks(cursorX: Float, cursorY: Float): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticOpenPalmLandmarks().toMutableList()
        lm[4] = com.example.gesture.LandmarkPoint(cursorX - 0.005f, cursorY)
        lm[8] = com.example.gesture.LandmarkPoint(cursorX + 0.005f, cursorY)
        return lm
    }

    private fun syntheticPeaceLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticClosedFistLandmarks().toMutableList()
        // Index extended
        lm[5] = com.example.gesture.LandmarkPoint(0.42f, 0.62f)
        lm[6] = com.example.gesture.LandmarkPoint(0.41f, 0.48f)
        lm[7] = com.example.gesture.LandmarkPoint(0.40f, 0.36f)
        lm[8] = com.example.gesture.LandmarkPoint(0.40f, 0.25f)
        // Middle extended
        lm[9] = com.example.gesture.LandmarkPoint(0.50f, 0.60f)
        lm[10] = com.example.gesture.LandmarkPoint(0.50f, 0.45f)
        lm[11] = com.example.gesture.LandmarkPoint(0.50f, 0.32f)
        lm[12] = com.example.gesture.LandmarkPoint(0.50f, 0.20f)
        return lm
    }

    private fun syntheticThreeFingersLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticPeaceLandmarks().toMutableList()
        lm[13] = com.example.gesture.LandmarkPoint(0.58f, 0.62f)
        lm[14] = com.example.gesture.LandmarkPoint(0.59f, 0.48f)
        lm[15] = com.example.gesture.LandmarkPoint(0.60f, 0.36f)
        lm[16] = com.example.gesture.LandmarkPoint(0.61f, 0.25f)
        return lm
    }

    private fun syntheticFourFingersLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticThreeFingersLandmarks().toMutableList()
        lm[17] = com.example.gesture.LandmarkPoint(0.66f, 0.66f)
        lm[18] = com.example.gesture.LandmarkPoint(0.68f, 0.54f)
        lm[19] = com.example.gesture.LandmarkPoint(0.70f, 0.44f)
        lm[20] = com.example.gesture.LandmarkPoint(0.72f, 0.34f)
        return lm
    }

    private fun syntheticThumbsUpLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticClosedFistLandmarks().toMutableList()
        // Thumb extended upward strongly above MCP
        lm[1] = com.example.gesture.LandmarkPoint(0.40f, 0.72f)
        lm[2] = com.example.gesture.LandmarkPoint(0.36f, 0.62f)
        lm[3] = com.example.gesture.LandmarkPoint(0.32f, 0.48f)
        lm[4] = com.example.gesture.LandmarkPoint(0.30f, 0.34f)
        return lm
    }

    private fun syntheticShakaLandmarks(): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticThumbsUpLandmarks().toMutableList()
        lm[17] = com.example.gesture.LandmarkPoint(0.66f, 0.66f)
        lm[18] = com.example.gesture.LandmarkPoint(0.68f, 0.54f)
        lm[19] = com.example.gesture.LandmarkPoint(0.70f, 0.44f)
        lm[20] = com.example.gesture.LandmarkPoint(0.72f, 0.34f)
        return lm
    }

    private fun syntheticMiddlePinchLandmarks(indexX: Float, indexY: Float): List<com.example.gesture.LandmarkPoint> {
        val lm = syntheticOpenPalmLandmarks().toMutableList()
        // Curl ring & pinky, keep index straight as cursor aim, touch thumb & middle tips
        lm[14] = com.example.gesture.LandmarkPoint(0.56f, 0.55f)
        lm[16] = com.example.gesture.LandmarkPoint(0.56f, 0.71f)
        lm[18] = com.example.gesture.LandmarkPoint(0.62f, 0.58f)
        lm[20] = com.example.gesture.LandmarkPoint(0.62f, 0.72f)
        lm[8] = com.example.gesture.LandmarkPoint(indexX, indexY)
        lm[4] = com.example.gesture.LandmarkPoint(0.52f, 0.48f)
        lm[12] = com.example.gesture.LandmarkPoint(0.528f, 0.48f)
        return lm
    }

    @Test
    fun silentGestureSuite_recognizesMultiFingerAndWakeWordGate() {
        // Unlocked full silent gesture suite
        val unlockedSm = com.example.gesture.HandGestureStateMachine(wakeWordRequired = false)

        val peace = syntheticPeaceLandmarks()
        assertEquals(null, unlockedSm.processLandmarks(peace, 100L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.PeaceNotifications, unlockedSm.processLandmarks(peace, 800L).second)

        val three = syntheticThreeFingersLandmarks()
        assertEquals(null, unlockedSm.processLandmarks(three, 2100L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.ThreeFingersQuickSettings, unlockedSm.processLandmarks(three, 2800L).second)

        val four = syntheticFourFingersLandmarks()
        assertEquals(null, unlockedSm.processLandmarks(four, 4100L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.FourFingersScreenshot, unlockedSm.processLandmarks(four, 4850L).second)

        val thumbs = syntheticThumbsUpLandmarks()
        assertEquals(null, unlockedSm.processLandmarks(thumbs, 6200L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.ThumbsUpVolumeUp, unlockedSm.processLandmarks(thumbs, 6850L).second)

        val shaka = syntheticShakaLandmarks()
        assertEquals(null, unlockedSm.processLandmarks(shaka, 8200L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.ShakaCallVolumeDown, unlockedSm.processLandmarks(shaka, 8850L).second)

        val midPinch = syntheticMiddlePinchLandmarks(indexX = 0.42f, indexY = 0.28f)
        assertEquals(null, unlockedSm.processLandmarks(midPinch, 10200L).second)
        val longPress = unlockedSm.processLandmarks(midPinch, 10280L).second
        assertTrue(longPress is com.example.gesture.TouchlessGestureAction.PinchHoldLongPress)

        // Gesture Wake Word Guard: Peace Sign unlock unlocks controls, Fist re-locks
        val guardedSm = com.example.gesture.HandGestureStateMachine(
            wakePreset = com.example.gesture.GestureWakePreset.PEACE_SIGN,
            wakeWordRequired = true
        )
        assertTrue(!guardedSm.isWakeUnlocked(100L))
        // Thumbs up blocked while locked
        assertEquals(null, guardedSm.processLandmarks(thumbs, 100L).second)
        assertEquals(null, guardedSm.processLandmarks(thumbs, 800L).second)

        // Peace Sign wakes & unlocks
        assertEquals(null, guardedSm.processLandmarks(peace, 1000L).second)
        val wakeEvt = guardedSm.processLandmarks(peace, 1700L).second
        assertEquals(
            com.example.gesture.TouchlessGestureAction.GestureWakeWordTriggered(com.example.gesture.GestureWakePreset.PEACE_SIGN),
            wakeEvt
        )
        assertTrue(guardedSm.isWakeUnlocked(2000L))

        // After cooldown + unlock, Three Fingers works silently
        assertEquals(null, guardedSm.processLandmarks(three, 3000L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.ThreeFingersQuickSettings, guardedSm.processLandmarks(three, 3700L).second)

        // Closed fist returns Home and re-locks wake guard
        val fist = syntheticClosedFistLandmarks()
        assertEquals(null, guardedSm.processLandmarks(fist, 5000L).second)
        assertEquals(com.example.gesture.TouchlessGestureAction.ClosedFistSleepHome, guardedSm.processLandmarks(fist, 5900L).second)
        assertTrue(!guardedSm.isWakeUnlocked(6000L))

        // Air cursor EMA tracking and PDF tutorial catalog sanity
        val cursor = unlockedSm.computePointerNorm(midPinch)
        assertNotNull(cursor)
        assertTrue(cursor!!.third)
        assertTrue(com.example.gesture.GestureTutorialPdfGenerator.FULL_GESTURE_LIST.size >= 10)
        assertEquals(com.example.gesture.GestureWakePreset.HAND_WAVE, com.example.gesture.GestureWakePreset.fromKey("hand_wave"))
    }

    @Test
    fun llmJsonExtractorAndAgentActionNormalization_handleFencesAndAliases() {
        val fenced = """
            Here is the step JSON:
            ```json
            {"action": "CLICK_TEXT", "target": "Send", "x": 0.85, "y": 0.90, "say": "Sending"}
            ```
            Done.
        """.trimIndent()
        val rawJson = com.example.ai.AiRouter.extractFirstJsonRawStatic(fenced)
        assertNotNull(rawJson)
        assertTrue(rawJson!!.startsWith("{") && rawJson.endsWith("}"))
        assertTrue(rawJson.contains("\"CLICK_TEXT\""))
        assertTrue(!com.example.ai.AiRouter.stripMarkdownFences(fenced).contains("```"))

        assertEquals("tap", com.example.automation.PhoneAgentLoop.normalizeAgentAction("CLICK_TEXT"))
        assertEquals("tap", com.example.automation.PhoneAgentLoop.normalizeAgentAction("CLICK_COORDS"))
        assertEquals("type", com.example.automation.PhoneAgentLoop.normalizeAgentAction("TYPE_TEXT"))
        assertEquals("open_app", com.example.automation.PhoneAgentLoop.normalizeAgentAction("OPEN_APP"))
        assertEquals("global", com.example.automation.PhoneAgentLoop.normalizeAgentAction("GLOBAL"))
        assertEquals("scroll", com.example.automation.PhoneAgentLoop.normalizeAgentAction("SCROLL"))
    }

    @Test
    fun customGestures_codecOverrideAndCursorSensitivity_workReliably() {
        val overrides = mapOf(
            com.example.gesture.GesturePoseSlot.PEACE_TWO.key to com.example.gesture.GestureOverrideEntry(
                slotKey = com.example.gesture.GesturePoseSlot.PEACE_TWO.key,
                actionKey = com.example.gesture.GestureTargetAction.OPEN_APP.key,
                payload = "WhatsApp"
            ),
            com.example.gesture.GesturePoseSlot.SHAKA.key to com.example.gesture.GestureOverrideEntry(
                slotKey = com.example.gesture.GesturePoseSlot.SHAKA.key,
                actionKey = com.example.gesture.GestureTargetAction.DISABLED.key
            )
        )
        val encodedOv = com.example.gesture.GestureCustomizationCodec.encodeOverrides(overrides)
        val decodedOv = com.example.gesture.GestureCustomizationCodec.decodeOverrides(encodedOv)
        assertEquals(2, decodedOv.size)
        assertEquals("WhatsApp", decodedOv[com.example.gesture.GesturePoseSlot.PEACE_TWO.key]?.payload)

        val customRules = listOf(
            com.example.gesture.CustomGestureRule(
                id = "cg_rock",
                name = "Next Song Rock",
                poseKey = com.example.gesture.CustomHandPose.ROCK_HORNS.key,
                actionKey = com.example.gesture.GestureTargetAction.MEDIA_NEXT.key,
                holdMs = 500L,
                enabled = true
            )
        )
        val encodedRules = com.example.gesture.GestureCustomizationCodec.encodeCustomRules(customRules)
        val decodedRules = com.example.gesture.GestureCustomizationCodec.decodeCustomRules(encodedRules)
        assertEquals(1, decodedRules.size)
        assertEquals("Next Song Rock", decodedRules.first().name)

        val sm = com.example.gesture.HandGestureStateMachine(
            cursorSensitivity = 1.4f,
            cursorSmoothing = 0.55f,
            gestureOverrides = decodedOv,
            customRules = decodedRules
        )

        // Sensitivity scales comfortable 0.80f camera coordinate closer to screen edge (> 0.88f)
        val edgePoint = syntheticPointingLandmarks(indexTipX = 0.80f, indexTipY = 0.25f)
        val ptr = sm.computePointerNorm(edgePoint, nowMs = 50L)
        assertNotNull(ptr)
        assertTrue(ptr!!.first > 0.88f)

        // Overridden Peace Sign launches OPEN_APP("WhatsApp")
        val peace = syntheticPeaceLandmarks()
        assertEquals(null, sm.processLandmarks(peace, 100L).second)
        val peaceTriggered = sm.processLandmarks(peace, 800L).second
        assertTrue(peaceTriggered is com.example.gesture.TouchlessGestureAction.CustomMappedAction)
        val mapped = peaceTriggered as com.example.gesture.TouchlessGestureAction.CustomMappedAction
        assertEquals(com.example.gesture.GestureTargetAction.OPEN_APP, mapped.targetAction)
        assertEquals("WhatsApp", mapped.payload)

        // Disabled Shaka does not trigger even after hold duration
        val shaka = syntheticShakaLandmarks()
        assertEquals(null, sm.processLandmarks(shaka, 2500L).second)
        assertEquals(null, sm.processLandmarks(shaka, 3300L).second)

        // Custom Rock Horns pose (Index + Pinky extended, thumb/middle/ring curled) triggers MEDIA_NEXT
        val rockHorns = syntheticClosedFistLandmarks().toMutableList().apply {
            this[5] = com.example.gesture.LandmarkPoint(0.42f, 0.62f)
            this[6] = com.example.gesture.LandmarkPoint(0.41f, 0.48f)
            this[7] = com.example.gesture.LandmarkPoint(0.40f, 0.36f)
            this[8] = com.example.gesture.LandmarkPoint(0.40f, 0.25f)
            this[17] = com.example.gesture.LandmarkPoint(0.66f, 0.66f)
            this[18] = com.example.gesture.LandmarkPoint(0.68f, 0.54f)
            this[19] = com.example.gesture.LandmarkPoint(0.70f, 0.44f)
            this[20] = com.example.gesture.LandmarkPoint(0.72f, 0.34f)
        }
        assertEquals(null, sm.processLandmarks(rockHorns, 4000L).second)
        val rockTriggered = sm.processLandmarks(rockHorns, 4600L).second
        assertTrue(rockTriggered is com.example.gesture.TouchlessGestureAction.CustomMappedAction)
        assertEquals(
            com.example.gesture.GestureTargetAction.MEDIA_NEXT,
            (rockTriggered as com.example.gesture.TouchlessGestureAction.CustomMappedAction).targetAction
        )
    }
}
