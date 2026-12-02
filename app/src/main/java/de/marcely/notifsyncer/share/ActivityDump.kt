package de.marcely.notifsyncer.share

/** Reads which apps have activities on which displays out of `dumpsys activity activities`. */
object ActivityDump {

    const val COMMAND = "dumpsys activity activities"

    private val DISPLAY = Regex("""Display #(\d+)|Display\{#(\d+)|mDisplayId=(\d+)""")

    /** The displays [packageName] has an activity on, in the order listed. */
    fun displaysOf(dump: String, packageName: String): Set<Int> {
        val found = LinkedHashSet<Int>()
        var display = 0
        for (line in dump.lineSequence()) {
            DISPLAY.find(line)?.let { m -> display = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt() }
            // Only the task lists say where an activity is: summary lines follow the last display's.
            if ("Hist " in line && " $packageName/" in line) found.add(display)
        }
        return found
    }
}
