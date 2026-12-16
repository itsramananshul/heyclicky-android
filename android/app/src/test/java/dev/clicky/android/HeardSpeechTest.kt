package dev.clicky.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeardSpeechTest {

    @Test
    fun dropsALeadingWakeWordInTheFormsRecognizersHearIt() {
        assertEquals("set an alarm for seven", HeardSpeech.withoutWakeWord("Hey Clicky, set an alarm for seven"))
        assertEquals("open maps", HeardSpeech.withoutWakeWord("ok quickie open maps"))
        assertEquals("what's this", HeardSpeech.withoutWakeWord("clicky what's this"))
        assertEquals("", HeardSpeech.withoutWakeWord("hey clicky!"))
    }

    @Test
    fun leavesOrdinarySpeechAlone() {
        assertEquals("set an alarm for seven", HeardSpeech.withoutWakeWord("set an alarm for seven"))
        assertEquals("these keys are clicky", HeardSpeech.withoutWakeWord("these keys are clicky"))
        assertFalse(HeardSpeech.startsWithWakeWord("these keys are clicky"))
        assertTrue(HeardSpeech.startsWithWakeWord("Hey clicky"))
    }

    @Test
    fun recognizesStopRequests() {
        assertTrue(HeardSpeech.isStopRequest("Stop!"))
        assertTrue(HeardSpeech.isStopRequest("hey clicky, never mind"))
        assertTrue(HeardSpeech.isStopRequest("wait"))
        assertFalse(HeardSpeech.isStopRequest("stop the timer"))
        assertFalse(HeardSpeech.isStopRequest("where do i cancel my subscription"))
    }
}
