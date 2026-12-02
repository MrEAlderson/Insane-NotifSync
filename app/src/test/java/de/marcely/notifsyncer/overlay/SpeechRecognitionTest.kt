package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.stt.Endpointer
import de.marcely.notifsyncer.overlay.stt.GoogleSpeechEngine
import de.marcely.notifsyncer.overlay.stt.ListenRequest
import de.marcely.notifsyncer.overlay.stt.SpeechText
import de.marcely.notifsyncer.overlay.ui.OverlayVoiceTranslations
import de.marcely.notifsyncer.overlay.ui.OverlayVoiceTranslations.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechRecognitionTest {

    private fun endpointer(segmentAfter: Int = Int.MAX_VALUE, segmentMax: Int = 1000) = Endpointer(
        Endpointer.Config(
            noSpeechTimeout = 200, endSilence = 50, speculateAfter = 15, maxSpeech = 2000,
            preRoll = 10, tailPad = 9, segmentAfter = segmentAfter, segmentMax = segmentMax
        )
    )

    private fun Endpointer.run(probability: Float, windows: Int): List<Endpointer.Event> =
        (1..windows).map { feed(probability) }.filter { it != Endpointer.Event.None }

    @Test
    fun onlyWhatIsLeftOfTheStartToneIsBlanked() {
        val request = ListenRequest(yesNo = true, languages = emptyList(), toneEndsAt = 1_260L)
        assertEquals(9, request.deafWindows(micOpenedAt = 1_000L, windowMs = 32))
        assertEquals(4, request.deafWindows(micOpenedAt = 1_150L, windowMs = 32))
        assertEquals(0, request.deafWindows(micOpenedAt = 1_400L, windowMs = 32))
        assertEquals(0, ListenRequest(yesNo = true, languages = emptyList()).deafWindows(1_000L, 32))
    }

    @Test
    fun silenceIsNoSpeech() {
        val e = endpointer()
        assertTrue(e.run(0f, 199).isEmpty())
        assertEquals(Endpointer.Event.NoSpeech, e.feed(0f))
    }

    @Test
    fun aBumpBeforeSpeakingDoesNotEndTheListening() {
        val e = endpointer()
        e.run(0f, 20)
        e.run(0.9f, 2)
        assertTrue(e.run(0f, 80).isEmpty())
        assertEquals(-1, e.speechStart)
        e.run(0.9f, 20)
        assertEquals(102, e.speechStart)
    }

    @Test
    fun aPauseIsGuessedThenEnds() {
        val e = endpointer()
        e.run(0f, 20)
        e.run(0.9f, 30)
        val events = e.run(0f, 50)
        assertEquals(listOf(Endpointer.Event.Speculate(10, 59), Endpointer.Event.SpeechEnded), events)
        assertEquals(10 until 59, e.tail())
    }

    @Test
    fun aWeakSyllableKeepsTheVoice() {
        val e = endpointer()
        e.run(0.9f, 10)
        assertTrue(e.run(0.4f, 100).isEmpty())
    }

    @Test
    fun longDictationIsCutAtAPause() {
        val e = endpointer(segmentAfter = 100)
        e.run(0.9f, 120)
        assertEquals(listOf(Endpointer.Event.Segment(0, 129)), e.run(0f, 20))
        // Nothing more said: no tail left to transcribe.
        assertEquals(null, e.tail())
        e.run(0.9f, 20)
        assertEquals(129 until 160, e.tail())
    }

    @Test
    fun talkWithoutAPauseIsCutBeforeTheLimit() {
        val e = endpointer(segmentMax = 100)
        e.run(0.9f, 70)
        e.run(0f, 2)
        assertEquals(listOf(Endpointer.Event.Segment(0, 72)), e.run(0.9f, 28))
    }

    @Test
    fun loopsAndInventedPhrasesAreDropped() {
        assertEquals("", SpeechText.cleanUp("ja ja ja ja ja ja"))
        assertEquals("", SpeechText.cleanUp("[BLANK_AUDIO]"))
        assertEquals("", SpeechText.cleanUp("Untertitel der Amara.org-Community"))
        assertEquals("ich komme gleich", SpeechText.cleanUp("ich komme gleich gleich gleich gleich gleich"))
        assertEquals("no no no", SpeechText.cleanUp("no no no"))
    }

    @Test
    fun foreignScriptIsNoticed() {
        assertTrue(SpeechText.isForeignScript("да", listOf("de", "en")))
        assertFalse(SpeechText.isForeignScript("да", listOf("de", "ru")))
        assertFalse(SpeechText.isForeignScript("ja", listOf("de")))
    }

    @Test
    fun quietAudioIsRaisedDespiteABump() {
        val audio = FloatArray(16000) { if (it % 2 == 0) 0.05f else -0.05f }
        audio[100] = 1f
        val prepared = SpeechText.prepareAudio(audio, 10)
        assertEquals(16020, prepared.size)
        assertEquals(0f, prepared[0], 0f)
        assertEquals(0.4f, prepared[10], 0.01f)
    }

    @Test
    fun talkIsNoAnswer() {
        assertEquals(Answer.UNKNOWN, OverlayVoiceTranslations.classifyAnswer("ja und dann sind wir noch zum Bäcker gefahren"))
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswer("yes please send it now"))
        assertEquals(Answer.RETRY, OverlayVoiceTranslations.classifyAnswer("nein, ändern"))
    }

    @Test
    fun aDisputedYesDoesNotSend() {
        assertEquals(Answer.UNKNOWN, OverlayVoiceTranslations.classifyAnswers(listOf("ja", "nein")))
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswers(listOf("jaha", "ja")))
        assertEquals(Answer.NO, OverlayVoiceTranslations.classifyAnswers(listOf("nein", "ja")))
    }

    @Test
    fun cancelCommandOnlyAlone() {
        assertTrue(OverlayVoiceTranslations.isCancelCommand("Abbrechen."))
        assertFalse(OverlayVoiceTranslations.isCancelCommand("Wir müssen das abbrechen"))
    }

    @Test
    fun theClearlySurerGuessGoesFirst() {
        assertEquals(listOf("b", "a"), GoogleSpeechEngine.surestFirst(listOf("a", "b"), floatArrayOf(0.3f, 0.9f)))
        assertEquals(listOf("a", "b"), GoogleSpeechEngine.surestFirst(listOf("a", "b"), floatArrayOf(0.8f, 0.9f)))
        assertEquals(listOf("a", "b"), GoogleSpeechEngine.surestFirst(listOf("a", " b "), floatArrayOf(0f, 0f)))
    }
}
