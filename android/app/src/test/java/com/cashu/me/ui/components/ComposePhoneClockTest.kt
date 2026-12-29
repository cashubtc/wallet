package com.cashu.me.ui.components

import androidx.compose.runtime.snapshots.Snapshot
import com.cashu.me.format.DateDisplay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ComposePhoneClockTest {
    private val previous = DateDisplay.phoneClock

    @Before
    fun installTheAppsClock() {
        DateDisplay.phoneClock = ComposePhoneClock
    }

    @After
    fun restore() {
        ComposePhoneClock.uses24Hours = null
        DateDisplay.phoneClock = previous
    }

    @Test
    fun aScreenThatWritesATimeIsToldWhenTheClockChanges() {
        val read = mutableListOf<Any>()
        Snapshot.observe(readObserver = read::add) { DateDisplay() }
        assertEquals(1, read.size)

        val changed = mutableSetOf<Any>()
        val observer = Snapshot.registerApplyObserver { states, _ -> changed.addAll(states) }
        DateDisplay.systemUses24HourClock = true
        Snapshot.sendApplyNotifications()
        observer.dispose()

        assertTrue(changed.containsAll(read))
        assertEquals(true, DateDisplay().uses24HourClock)
    }
}
