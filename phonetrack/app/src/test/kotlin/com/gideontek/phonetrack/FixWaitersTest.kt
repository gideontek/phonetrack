package com.gideontek.phonetrack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FixWaitersTest {
    private val alice = "+15551234567"
    private val bob = "+15550002222"
    private val window = FixWaiters.WINDOW_MS

    @Test
    fun aLateJoinerGetsAFullWindow() {
        val waiters = FixWaiters.join(FixWaiters.join(emptyList(), alice, 0), bob, 50_000)
        assertEquals(listOf(FixWaiter(alice, window), FixWaiter(bob, 50_000 + window)), waiters)
        assertEquals(window, FixWaiters.nextDeadline(waiters))
    }

    @Test
    fun askingAgainInAnySpellingKeepsTheFirstRequest() {
        val waiters = FixWaiters.join(emptyList(), alice, 0)
        assertEquals(waiters, FixWaiters.join(waiters, alice, 10_000))
        assertEquals(waiters, FixWaiters.join(waiters, "555-123-4567", 10_000))
    }

    @Test
    fun onlyThoseWhoseTimeIsUpExpire() {
        val a = FixWaiter(alice, 100)
        val b = FixWaiter(bob, 200)
        assertEquals(emptyList<FixWaiter>() to listOf(a, b), FixWaiters.expire(listOf(a, b), 99))
        assertEquals(listOf(a) to listOf(b), FixWaiters.expire(listOf(a, b), 100))
        assertEquals(listOf(a, b) to emptyList<FixWaiter>(), FixWaiters.expire(listOf(a, b), 200))
    }

    @Test
    fun renewGivesEveryoneAFullWindow() {
        val renewed = FixWaiters.renew(listOf(FixWaiter(alice, 100), FixWaiter(bob, 200)), 1_000)
        assertEquals(listOf(FixWaiter(alice, 1_000 + window), FixWaiter(bob, 1_000 + window)), renewed)
    }

    @Test
    fun nobodyWaitingHasNoDeadline() {
        assertNull(FixWaiters.nextDeadline(emptyList()))
    }
}
