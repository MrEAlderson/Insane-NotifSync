package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockDetectionTest {

    private fun detect(
        pkg: String = "com.google.android.deskclock",
        category: String? = null,
        title: String = "",
        text: String = "",
        chronometer: Boolean = false,
        countDown: Boolean = false
    ) = detectClockKind(pkg, category, title, text, 1_000L, chronometer, countDown)

    @Test
    fun runningTimerFromAnyApp() {
        val info = detect(pkg = "com.example.kitchen", title = "Pasta", chronometer = true, countDown = true)
        assertEquals(OverlayItemKind.TIMER, info.kind)
        assertTrue(info.running)
        assertEquals(1_000L, info.base)
    }

    @Test
    fun pausedTimerInClockApp() {
        val info = detect(title = "Timer", text = "4:32 · Paused")
        assertEquals(OverlayItemKind.TIMER, info.kind)
        assertEquals(false, info.running)
    }

    @Test
    fun upcomingAlarm() {
        assertEquals(OverlayItemKind.ALARM, detect(title = "Upcoming alarm", text = "Wed 7:00 AM").kind)
        assertEquals(OverlayItemKind.ALARM, detect(pkg = "com.sec.android.app.clockpackage", title = "Anstehender Wecker", text = "Mi. 07:00").kind)
        assertEquals(OverlayItemKind.ALARM, detect(pkg = "com.example.alarmapp", category = "alarm", title = "Wake up").kind)
    }

    @Test
    fun stopwatch() {
        assertEquals(OverlayItemKind.STOPWATCH, detect(category = "stopwatch", chronometer = true).kind)
        assertEquals(OverlayItemKind.STOPWATCH, detect(title = "Stopwatch", chronometer = true).kind)
    }

    @Test
    fun clockAppsOwnLayout() {
        val timer = detectClockKind("com.google.android.deskclock", null, "", "", 0L, false, false,
            ClockViews.Info(base = 50_000L, countDown = true, running = true, shownTime = "4:32", details = listOf("Pasta")))
        assertEquals(OverlayItemKind.TIMER, timer.kind)
        assertEquals(50_000L, timer.base)
        assertTrue(timer.running)

        val stopwatch = detectClockKind("com.google.android.deskclock", null, "", "", 0L, false, false,
            ClockViews.Info(base = 10_000L, countDown = false, running = false, shownTime = "1:02", details = listOf("Lap 3")))
        assertEquals(OverlayItemKind.STOPWATCH, stopwatch.kind)
        assertEquals(listOf("Lap 3"), stopwatch.details)
        assertEquals("1:02", stopwatch.shownTime)
    }

    @Test
    fun ringing() {
        // Samsung's "Alarm and timer alerts" notification: title only, no time, no buttons.
        val timer = detectClockKind("com.sec.android.app.clockpackage", "alarm", "Timer", "", 5_000L, false, false, ringing = true)
        assertEquals(OverlayItemKind.TIMER, timer.kind)
        assertTrue(timer.ringing)

        val alarm = detectClockKind("com.sec.android.app.clockpackage", "alarm", "Alarm", "7:00", 5_000L, false, false, ringing = true)
        assertEquals(OverlayItemKind.ALARM, alarm.kind)
        assertTrue(alarm.ringing)
    }

    @Test
    fun ringingAcrossBrands() {
        // Google / AOSP Clock: a running timer is in the alarm category from a foreground service,
        // but has a live time: not ringing.
        assertEquals(false, isRingingAlarm("alarm", "com.google.android.deskclock", hasFullScreenIntent = false, isForegroundService = true, hasLiveTime = true))
        // Google / AOSP "Time's up" and ringing alarms: full-screen alert.
        assertEquals(true, isRingingAlarm("alarm", "com.google.android.deskclock", hasFullScreenIntent = true, isForegroundService = true, hasLiveTime = true))
        // Oppo / Vivo style without the category, but from a clock app with a full-screen alert.
        assertEquals(true, isRingingAlarm(null, "com.android.BBKClock", hasFullScreenIntent = true, isForegroundService = false, hasLiveTime = false))
        // Samsung's extra "ringing" notification: alarm category, foreground service, no time.
        assertEquals(true, isRingingAlarm("alarm", "com.sec.android.app.clockpackage", hasFullScreenIntent = false, isForegroundService = true, hasLiveTime = false))
        // Upcoming-alarm reminder: neither.
        assertEquals(false, isRingingAlarm("alarm", "com.google.android.deskclock", hasFullScreenIntent = false, isForegroundService = false, hasLiveTime = false))
        // An incoming call's full-screen alert is no alarm.
        assertEquals(false, isRingingAlarm("call", "com.google.android.dialer", hasFullScreenIntent = true, isForegroundService = true, hasLiveTime = false))
    }

    @Test
    fun ringingTimerWithLiveTimeKeepsIt() {
        val info = detectClockKind("com.google.android.deskclock", "alarm", "Time's up", "", 0L, false, false,
            ClockViews.Info(base = 9_000L, countDown = true, running = true, shownTime = "-0:03", details = emptyList()), ringing = true)
        assertEquals(OverlayItemKind.TIMER, info.kind)
        assertTrue(info.ringing)
        assertTrue(info.running)
        assertEquals(9_000L, info.base)
    }

    @Test
    fun otherBrandsAndLanguages() {
        assertTrue(isClockPackage("com.android.BBKClock"))       // Vivo
        assertTrue(isClockPackage("com.htc.android.worldclock")) // HTC
        assertTrue(isClockPackage("com.coloros.alarmclock"))     // Oppo / Realme
        assertTrue(isClockPackage("com.hihonor.deskclock"))      // Honor
        assertEquals(OverlayItemKind.TIMER, detect(pkg = "com.android.BBKClock", title = "タイマー", text = "4:32").kind)
        assertEquals(OverlayItemKind.ALARM, detect(pkg = "com.coloros.alarmclock", title = "闹钟", text = "07:00").kind)
        // Title in a language without known words: the (English) channel ID tells.
        assertEquals(OverlayItemKind.ALARM, detectClockKind("com.android.deskclock", null, "Ξυπνώ", "07:00", 0L, false, false, channelId = "upcoming_alarm").kind)
        // Any app's chronometer in the alarm category counts as a running timer.
        assertEquals(OverlayItemKind.TIMER, detect(pkg = "com.example.cooking", category = "alarm", chronometer = true).kind)
    }

    @Test
    fun otherNotificationsStayNormal() {
        assertEquals(OverlayItemKind.NORMAL, detect(pkg = "com.whatsapp", title = "Anna", text = "See you at 7:00").kind)
        assertEquals(OverlayItemKind.NORMAL, detect(title = "Bedtime", text = "Time to wind down").kind)
    }
}
