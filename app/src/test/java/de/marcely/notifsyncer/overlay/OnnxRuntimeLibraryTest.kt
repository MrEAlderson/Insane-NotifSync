package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.stt.OnnxRuntimeLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OnnxRuntimeLibraryTest {
    /** The Java part in the APK only works with the native library of the same version. */
    @Test
    fun downloadsTheVersionTheAppIsBuiltWith() {
        val versions = File("../gradle/libs.versions.toml").readText()
        assertTrue("onnxruntime = \"${OnnxRuntimeLibrary.VERSION}\"" in versions)
    }

    @Test
    fun everyProcessorTypeHasItsOwnLibrary() {
        val files = listOf(
            OnnxRuntimeLibrary.file("arm", is64Bit = true),
            OnnxRuntimeLibrary.file("arm", is64Bit = false),
            OnnxRuntimeLibrary.file("x86", is64Bit = true)
        )
        // The size is what tells a file for another processor type apart on the device.
        assertEquals(3, files.map { it.sizeBytes }.distinct().size)
        assertEquals(3, files.map { it.packed }.distinct().size)
        for (file in files) assertEquals(file.packed!!.length, file.downloadBytes)
    }
}
