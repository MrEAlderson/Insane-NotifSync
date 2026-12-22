package de.marcely.notifsyncer.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsSchemaTest {
    /** A setting missing in the schema would silently get lost when settings are imported. */
    @Test
    fun knowsEverySettingWithItsType() {
        val source = File("src/main/java/de/marcely/notifsyncer/settings/SettingsManager.kt").readText()
        val reads = Regex("""prefs\.get(Boolean|Int|Float|Long|StringSet|String)\("([^"]+)"""").findAll(source)
            .map { it.groupValues[2] to it.groupValues[1] }.toSet()
        assertTrue("Found only ${reads.size}", reads.size > 60)
        for ((key, type) in reads) {
            val sample: Any = when (type) {
                "Boolean" -> true
                "Int" -> 1
                "Float" -> 1f
                "StringSet" -> setOf("a")
                "String" -> "a"
                else -> error("No $type settings are expected: $key")
            }
            assertFalse("$key is missing", key !in SettingsSchema.keys)
            assertFalse("$key isn't $type", SettingsSchema.isUnreadable(key, sample))
        }
    }

    @Test
    fun refusesOtherTypes() {
        assertTrue(SettingsSchema.isUnreadable("overlay_icon_size", "56"))
        assertTrue(SettingsSchema.isUnreadable("overlay_icon_size", 56f))
        assertNull(SettingsSchema.accept("overlay_icon_size", "56"))
        assertNull(SettingsSchema.accept("overlay_enabled", null))
        assertNull(SettingsSchema.accept("not_a_setting", 1))
        assertFalse(SettingsSchema.isUnreadable("not_a_setting", 1))
    }

    @Test
    fun bringsNumbersIntoTheirRange() {
        assertEquals(200, SettingsSchema.accept("overlay_icon_size", 100_000))
        assertEquals(56, SettingsSchema.accept("overlay_icon_size", 56))
        assertEquals(0.2f, SettingsSchema.accept("overlay_icon_opacity", -3f))
        assertNull(SettingsSchema.accept("overlay_icon_opacity", Float.NaN))
        assertEquals(Int.MIN_VALUE, SettingsSchema.accept("overlay_icon_x", Int.MIN_VALUE))
    }
}
