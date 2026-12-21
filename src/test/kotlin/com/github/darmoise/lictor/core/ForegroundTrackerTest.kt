package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FakeScheduler
import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundTrackerTest {
    private val events = mutableListOf<String>()
    private val sched = FakeScheduler()
    private val tracker = ForegroundTracker(
        sched,
        object : ForegroundTracker.Listener {
            override fun onForeground() {
                events += "fg"
            }

            override fun onBackground() {
                events += "bg"
            }
        },
    )

    @Test
    fun backgroundIsDebouncedAndRotationIsIgnored() {
        tracker.activityStarted(1)
        tracker.activityStarted(2) // second activity
        tracker.activityStopped(2)
        sched.advance(5000)
        assertEquals(listOf("fg"), events)
        tracker.activityStopped(1)
        sched.advance(999)
        assertEquals(listOf("fg"), events)
        sched.advance(1)
        assertEquals(listOf("fg", "bg"), events)
        // rotation: stop, then start of a new instance within a second
        tracker.activityStarted(3)
        tracker.activityStopped(3)
        sched.advance(500)
        tracker.activityStarted(4)
        sched.advance(5000)
        assertEquals(listOf("fg", "bg", "fg"), events)
    }

    @Test
    fun stopOfAnUnknownActivityDoesNotGoBackground() {
        tracker.activityStopped(9)
        sched.advance(2000)
        tracker.activityStarted(1)
        assertEquals(listOf("fg"), events)
        sched.advance(2000)
        assertEquals(listOf("fg"), events)
    }

    @Test
    fun checkNowAfterLazyInitMakesTheNextStopABackgroundEvent() {
        tracker.checkNow() // an activity started before the library was created
        assertEquals(listOf("fg"), events)
        tracker.activityStopped(1) // that activity was never reported
        sched.advance(1000)
        assertEquals(listOf("fg", "bg"), events)
        tracker.activityStarted(1)
        assertEquals(listOf("fg", "bg", "fg"), events)
    }

    @Test
    fun lazyInitWithASecondActivityDoesNotFalselyGoBackground() {
        tracker.checkNow() // activity A is visible but unknown to the tracker
        tracker.activityStarted(2) // B opens on top
        tracker.activityStopped(1) // A stops: B is still visible
        sched.advance(5000)
        assertEquals("no background event while B is visible", listOf("fg", "fg"), events)
        tracker.activityStopped(2)
        sched.advance(1000)
        assertEquals(listOf("fg", "fg", "bg"), events)
    }

    @Test
    fun startAfterCheckNowWithoutStopIsANewForeground() {
        tracker.checkNow()
        sched.advance(130_000)
        tracker.activityStarted(1) // the user comes back from the browser
        assertEquals(listOf("fg", "fg"), events)
        tracker.activityStarted(2)
        assertEquals("a second activity is not a new foreground", listOf("fg", "fg"), events)
    }

    @Test
    fun eventsKeepTheirOrderUnderConcurrency() {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val real = ExecutorScheduler()
        val t = ForegroundTracker(
            real,
            object : ForegroundTracker.Listener {
                override fun onForeground() {
                    seen += "fg"
                }

                override fun onBackground() {
                    seen += "bg"
                }
            },
            debounceMillis = 1,
        )
        repeat(2000) {
            t.activityStarted(it)
            t.activityStopped(it)
            if (it % 7 == 0) Thread.sleep(0, 200_000)
        }
        Thread.sleep(100)
        val list = seen.toList()
        for (i in list.indices) assertEquals("event $i", if (i % 2 == 0) "fg" else "bg", list[i])
    }
}
