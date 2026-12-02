package de.marcely.notifsyncer.share

import de.marcely.notifsyncer.share.DriveByAuto.Answer
import org.junit.Assert.assertEquals
import org.junit.Test

class DriveByAutoTest {

    @Test
    fun escapesColonsForTheContentTool() {
        assertEquals("""intent\:1.5,2.5#Intent;scheme=geo;end""", DriveByAuto.bindingValue("intent:1.5,2.5#Intent;scheme=geo;end"))
    }

    @Test
    fun findsTheDisplaysOfAnApp() {
        val dump = """
            Display #3 (activities from top to bottom):
                * Hist  #0: ActivityRecord{a u0 de.marcely.testauto/.CarActivity} t2}
            Display #0 (activities from top to bottom):
                * Hist  #0: ActivityRecord{b u0 com.example.maps/.Main} t1}
            Display #2 (activities from top to bottom):
                * Hist  #0: ActivityRecord{c u0 de.marcely.testauto/.projection.CarProjectionActivity} t3}
            ResumedActivity: ActivityRecord{b u0 com.example.maps/.Main} t1}
        """.trimIndent()
        assertEquals(setOf(3, 2), ActivityDump.displaysOf(dump, "de.marcely.testauto"))
        assertEquals(setOf(0), ActivityDump.displaysOf(dump, "com.example.maps"))
    }

    @Test
    fun readsWhatTheProviderSays() {
        assertEquals(Answer.TAKEN, DriveByAuto.answerOf("Result: Bundle[{covered=false, handled=true}]"))
        assertEquals(Answer.LEFT, DriveByAuto.answerOf("Result: Bundle[{covered=false, handled=false}]"))
        assertEquals(Answer.NOT_LISTENING, DriveByAuto.answerOf("Result: Bundle[{}]"))
        assertEquals(Answer.UNAVAILABLE, DriveByAuto.answerOf("Error while accessing provider"))
        assertEquals(Answer.UNAVAILABLE, DriveByAuto.answerOf(""))
    }
}
