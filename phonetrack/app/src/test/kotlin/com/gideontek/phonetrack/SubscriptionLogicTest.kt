package com.gideontek.phonetrack

import org.junit.Assert.*
import org.junit.Test

class SubscriptionLogicTest {

    private fun sub(
        freqMinutes: Int = 15,
        lastSentAt: Long = 0L,
        expiresAt: Long = Long.MAX_VALUE,
        lastLat: Double = 0.0,
        lastLon: Double = 0.0,
        distMeters: Int = 200
    ) = Subscription(
        number = "+1234567890",
        distMeters = distMeters,
        freqMinutes = freqMinutes,
        durationHours = 4,
        subscribedAt = 0L,
        expiresAt = expiresAt,
        lastLat = lastLat,
        lastLon = lastLon,
        lastSentAt = lastSentAt
    )

    // -------------------------------------------------------------------------
    // nextTickDelay
    // -------------------------------------------------------------------------

    @Test
    fun `nextTickDelay empty list returns MAX`() {
        assertEquals(SubscriptionLogic.MAX_TICK_MS, SubscriptionLogic.nextTickDelay(emptyList(), 0L))
    }

    @Test
    fun `nextTickDelay past due clamps to MIN`() {
        // lastSentAt=0, freqMinutes=15 → nextDueAt=900_000; now=1_000_000 → delay=-100_000 → MIN
        val s = sub(freqMinutes = 15, lastSentAt = 0L)
        assertEquals(SubscriptionLogic.MIN_TICK_MS, SubscriptionLogic.nextTickDelay(listOf(s), 1_000_000L))
    }

    @Test
    fun `nextTickDelay future within bounds`() {
        // lastSentAt=0, freqMinutes=5 → nextDueAt=300_000; now=0 → delay=300_000 (in bounds)
        val s = sub(freqMinutes = 5, lastSentAt = 0L)
        assertEquals(300_000L, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay far future clamps to MAX`() {
        // lastSentAt=0, freqMinutes=60 → nextDueAt=3_600_000; now=0 → delay=3_600_000 > MAX → MAX
        val s = sub(freqMinutes = 60, lastSentAt = 0L)
        assertEquals(SubscriptionLogic.MAX_TICK_MS, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay multi-sub picks soonest`() {
        val s1 = sub(freqMinutes = 10, lastSentAt = 0L) // nextDueAt=600_000
        val s2 = sub(freqMinutes = 5, lastSentAt = 0L)  // nextDueAt=300_000
        assertEquals(300_000L, SubscriptionLogic.nextTickDelay(listOf(s1, s2), 0L))
    }

    @Test
    fun `nextTickDelay exactly at MIN boundary`() {
        // freqMinutes=1 → nextDueAt=60_000; now=0 → delay=60_000 = MIN_TICK_MS
        val s = sub(freqMinutes = 1, lastSentAt = 0L)
        assertEquals(SubscriptionLogic.MIN_TICK_MS, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay exactly at MAX boundary`() {
        // freqMinutes=15 → nextDueAt=900_000; now=0 → delay=900_000 = MAX_TICK_MS
        val s = sub(freqMinutes = 15, lastSentAt = 0L)
        assertEquals(SubscriptionLogic.MAX_TICK_MS, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay uses lastSentAt offset correctly`() {
        // lastSentAt=200_000, freqMinutes=5 → nextDueAt=500_000; now=300_000 → delay=200_000
        val s = sub(freqMinutes = 5, lastSentAt = 200_000L)
        assertEquals(200_000L, SubscriptionLogic.nextTickDelay(listOf(s), 300_000L))
    }

    // Expiry: the tick that removes an expired subscription also sends "subscription ended".

    @Test
    fun `nextTickDelay wakes for an expiry before the next due time`() {
        val s = sub(freqMinutes = 15, lastSentAt = 0L, expiresAt = 400_000L)
        assertEquals(400_000L, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay ignores an expiry after the next due time`() {
        val s = sub(freqMinutes = 5, lastSentAt = 0L, expiresAt = 400_000L)
        assertEquals(300_000L, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay expiry under a minute away clamps to MIN`() {
        val s = sub(freqMinutes = 15, lastSentAt = 0L, expiresAt = 10_000L)
        assertEquals(SubscriptionLogic.MIN_TICK_MS, SubscriptionLogic.nextTickDelay(listOf(s), 0L))
    }

    @Test
    fun `nextTickDelay picks the soonest due time or expiry of several subscribers`() {
        val dueAt600 = sub(freqMinutes = 10, lastSentAt = 0L)
        val expiresAt500 = sub(freqMinutes = 15, lastSentAt = 0L, expiresAt = 500_000L)
        val dueAt300 = sub(freqMinutes = 5, lastSentAt = 0L, expiresAt = 700_000L)
        assertEquals(500_000L, SubscriptionLogic.nextTickDelay(listOf(dueAt600, expiresAt500), 0L))
        assertEquals(300_000L, SubscriptionLogic.nextTickDelay(listOf(dueAt600, expiresAt500, dueAt300), 0L))
    }

    @Test
    fun `the tick for an expiry takes no fix when nobody is due`() {
        val ending = sub(freqMinutes = 15, lastSentAt = 0L, expiresAt = 400_000L)
        val other = sub(freqMinutes = 15, lastSentAt = 0L)
        val now = SubscriptionLogic.nextTickDelay(listOf(ending, other), 0L)
        assertEquals(listOf(ending), SubscriptionLogic.expiredSubs(listOf(ending, other), now))
        val due = SubscriptionLogic.dueSubs(listOf(other), now)
        assertFalse(SubscriptionLogic.shouldFetch(smsEnabled = true, dueCount = due.size))
    }

    // -------------------------------------------------------------------------
    // shouldSend
    // -------------------------------------------------------------------------

    @Test
    fun `shouldSend first update (lat=0 lon=0) always true`() {
        assertTrue(SubscriptionLogic.shouldSend(0.0, 0.0, 0f, 200))
    }

    @Test
    fun `shouldSend first update ignores large threshold`() {
        assertTrue(SubscriptionLogic.shouldSend(0.0, 0.0, 0f, 10_000))
    }

    @Test
    fun `shouldSend below threshold returns false`() {
        assertFalse(SubscriptionLogic.shouldSend(1.0, 1.0, 50f, 200))
    }

    @Test
    fun `shouldSend at threshold returns true`() {
        assertTrue(SubscriptionLogic.shouldSend(1.0, 1.0, 200f, 200))
    }

    @Test
    fun `shouldSend above threshold returns true`() {
        assertTrue(SubscriptionLogic.shouldSend(1.0, 1.0, 300f, 200))
    }

    @Test
    fun `shouldSend threshold zero always true`() {
        assertTrue(SubscriptionLogic.shouldSend(1.0, 1.0, 0f, 0))
    }

    // -------------------------------------------------------------------------
    // canAdd (subscription cap)
    // -------------------------------------------------------------------------

    private fun subFor(number: String, expiresAt: Long) = sub(expiresAt = expiresAt).copy(number = number)

    @Test
    fun `canAdd allows a new subscriber below the cap`() {
        val subs = listOf(subFor("+15550000001", 9_999L), subFor("+15550000002", 9_999L))
        assertTrue(SubscriptionLogic.canAdd(subs, "+15550000003", 1_000L, max = 3))
    }

    @Test
    fun `canAdd refuses a new subscriber at the cap`() {
        val subs = listOf(subFor("+15550000001", 9_999L), subFor("+15550000002", 9_999L))
        assertFalse(SubscriptionLogic.canAdd(subs, "+15550000003", 1_000L, max = 2))
    }

    @Test
    fun `canAdd always lets an existing subscriber replace their own at the cap`() {
        val subs = listOf(subFor("+15550000001", 9_999L), subFor("+15550000002", 9_999L))
        assertTrue(SubscriptionLogic.canAdd(subs, "+15550000001", 1_000L, max = 2))
    }

    @Test
    fun `canAdd recognises the same subscriber under another spelling`() {
        val subs = listOf(subFor("+15551234567", 9_999L))
        assertTrue(SubscriptionLogic.canAdd(subs, "555-123-4567", 1_000L, max = 1))
    }

    @Test
    fun `canAdd does not count expired subscriptions against the cap`() {
        val subs = listOf(subFor("+15550000001", 500L), subFor("+15550000002", 9_999L))
        assertTrue(SubscriptionLogic.canAdd(subs, "+15550000003", 1_000L, max = 2))
    }

    @Test
    fun `canAdd with no subscriptions allows one`() {
        assertTrue(SubscriptionLogic.canAdd(emptyList(), "+15550000001", 1_000L, max = 1))
    }

    // -------------------------------------------------------------------------
    // shouldFetch
    // -------------------------------------------------------------------------

    @Test
    fun `shouldFetch false when listener disabled even if subs are due`() {
        assertFalse(SubscriptionLogic.shouldFetch(smsEnabled = false, dueCount = 3))
    }

    @Test
    fun `shouldFetch false when enabled but nothing due`() {
        assertFalse(SubscriptionLogic.shouldFetch(smsEnabled = true, dueCount = 0))
    }

    @Test
    fun `shouldFetch true when enabled and a sub is due`() {
        assertTrue(SubscriptionLogic.shouldFetch(smsEnabled = true, dueCount = 1))
    }

    // -------------------------------------------------------------------------
    // expiredSubs
    // -------------------------------------------------------------------------

    @Test
    fun `expiredSubs mix returns only expired`() {
        val expired = sub(expiresAt = 500L)
        val active = sub(expiresAt = 2000L)
        assertEquals(listOf(expired), SubscriptionLogic.expiredSubs(listOf(expired, active), 1000L))
    }

    @Test
    fun `expiredSubs all expired`() {
        val s1 = sub(expiresAt = 100L)
        val s2 = sub(expiresAt = 200L)
        assertEquals(listOf(s1, s2), SubscriptionLogic.expiredSubs(listOf(s1, s2), 1000L))
    }

    @Test
    fun `expiredSubs none expired`() {
        val s = sub(expiresAt = 2000L)
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.expiredSubs(listOf(s), 1000L))
    }

    // -------------------------------------------------------------------------
    // dueSubs
    // -------------------------------------------------------------------------

    @Test
    fun `dueSubs none due`() {
        // now=100, lastSentAt=0, freqMinutes=15 → 100 < 900_000 → not due
        val s = sub(freqMinutes = 15, lastSentAt = 0L)
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.dueSubs(listOf(s), 100L))
    }

    @Test
    fun `dueSubs some due`() {
        val due = sub(freqMinutes = 15, lastSentAt = 0L)          // 1_000_000 >= 900_000 ✓
        val notDue = sub(freqMinutes = 15, lastSentAt = 999_000L) // 1_000 < 900_000 ✗
        assertEquals(listOf(due), SubscriptionLogic.dueSubs(listOf(due, notDue), 1_000_000L))
    }

    @Test
    fun `dueSubs all due`() {
        val s1 = sub(freqMinutes = 1, lastSentAt = 0L)  // 1_000_000 >= 60_000 ✓
        val s2 = sub(freqMinutes = 5, lastSentAt = 0L)  // 1_000_000 >= 300_000 ✓
        assertEquals(listOf(s1, s2), SubscriptionLogic.dueSubs(listOf(s1, s2), 1_000_000L))
    }

    // -------------------------------------------------------------------------
    // recordCheck: a due check that finds too little movement uses up that interval
    // -------------------------------------------------------------------------

    private val t0 = 1_000_000L
    private val interval = 15 * 60_000L

    /** Last sent at t0 from 37.0, -122.0; due at t0 + 15 min. */
    private fun tracked() = sub(freqMinutes = 15, lastSentAt = t0, lastLat = 37.0, lastLon = -122.0)

    private fun checkedOnly(s: Subscription, at: Long, lat: Double = 37.0) =
        SubscriptionLogic.recordCheck(listOf(s), checked = listOf(s.number), sent = emptyList(), lat, -122.0, at)

    @Test
    fun `stationary subscriber is not due again until one interval after the check`() {
        val checkAt = t0 + interval
        val subs = checkedOnly(tracked(), checkAt)
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.dueSubs(subs, checkAt + 60_000L))
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.dueSubs(subs, checkAt + interval - 1))
        assertEquals(subs, SubscriptionLogic.dueSubs(subs, checkAt + interval))
    }

    @Test
    fun `next delay after a check without a send is the interval`() {
        val checkAt = t0 + interval
        assertEquals(interval, SubscriptionLogic.nextTickDelay(checkedOnly(tracked(), checkAt), checkAt))
    }

    @Test
    fun `next delay after a check without a send uses a custom interval`() {
        val checkAt = t0 + 240_000L
        val subs = checkedOnly(tracked().copy(freqMinutes = 4), checkAt)
        assertEquals(240_000L, SubscriptionLogic.nextTickDelay(subs, checkAt))
    }

    @Test
    fun `slow drift is measured from the last sent position`() {
        // About 110 m per interval, threshold 200 m: the second check reaches it.
        val after = checkedOnly(tracked(), t0 + interval, lat = 37.001).single()
        assertEquals(37.0, after.lastLat, 0.0)
        assertEquals(-122.0, after.lastLon, 0.0)
        assertEquals("sending time is shown to the owner", t0, after.lastSentAt)
    }

    @Test
    fun `a send moves the position and both times`() {
        val at = t0 + interval
        val s = tracked()
        val after = SubscriptionLogic.recordCheck(listOf(s), listOf(s.number), listOf(s.number), 37.01, -122.01, at).single()
        assertEquals(s.copy(lastLat = 37.01, lastLon = -122.01, lastSentAt = at, lastCheckedAt = at), after)
    }

    @Test
    fun `recordCheck leaves subscribers that were not checked alone`() {
        val s = tracked()
        val other = tracked().copy(number = "+15550000002")
        val after = SubscriptionLogic.recordCheck(listOf(s, other), listOf(s.number), emptyList(), 38.0, -122.0, t0 + interval)
        assertEquals(other, after[1])
    }

    @Test
    fun `a send outside the interval check also restarts the interval`() {
        // e.g. the low-battery alert or a one-shot reply after the last check
        val s = tracked().copy(lastSentAt = t0 + 300_000L, lastCheckedAt = t0)
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.dueSubs(listOf(s), t0 + interval))
        assertEquals(listOf(s), SubscriptionLogic.dueSubs(listOf(s), t0 + interval + 300_000L))
    }

    @Test
    fun `without a recorded check the subscriber stays due`() {
        // A failed fix records nothing, so the retry a few minutes later still finds it due.
        assertEquals(listOf(tracked()), SubscriptionLogic.dueSubs(listOf(tracked()), t0 + interval + 300_000L))
    }

    @Test
    fun `nextTickDelay after successful send uses custom 4min freq`() {
        val T = 1_000_000L
        val s = sub(freqMinutes = 4, lastSentAt = T)   // just sent
        // nextDueAt = T + 240_000; now = T → delay = 240_000 (within [MIN, MAX])
        assertEquals(240_000L, SubscriptionLogic.nextTickDelay(listOf(s), T))
    }

    @Test
    fun `dueSubs custom 4min freq not yet due 3min after send`() {
        val T = 1_000_000L
        val s = sub(freqMinutes = 4, lastSentAt = T)
        // now - T = 180_000 < 240_000 → not due
        assertEquals(emptyList<Subscription>(), SubscriptionLogic.dueSubs(listOf(s), T + 180_000L))
    }

    @Test
    fun `dueSubs custom 4min freq exactly due after 4min`() {
        val T = 1_000_000L
        val s = sub(freqMinutes = 4, lastSentAt = T)
        // now - T = 240_000 >= 240_000 → due
        assertEquals(listOf(s), SubscriptionLogic.dueSubs(listOf(s), T + 240_000L))
    }

    // -------------------------------------------------------------------------
    // bearingToArrow
    // -------------------------------------------------------------------------

    @Test fun `bearingToArrow 0 north`()          { assertEquals("⇑", SubscriptionLogic.bearingToArrow(0f)) }
    @Test fun `bearingToArrow 45 northeast`()     { assertEquals("⇗", SubscriptionLogic.bearingToArrow(45f)) }
    @Test fun `bearingToArrow 90 east`()          { assertEquals("⇒", SubscriptionLogic.bearingToArrow(90f)) }
    @Test fun `bearingToArrow 135 southeast`()    { assertEquals("⇘", SubscriptionLogic.bearingToArrow(135f)) }
    @Test fun `bearingToArrow 180 south`()        { assertEquals("⇓", SubscriptionLogic.bearingToArrow(180f)) }
    @Test fun `bearingToArrow 225 southwest`()    { assertEquals("⇙", SubscriptionLogic.bearingToArrow(225f)) }
    @Test fun `bearingToArrow 270 west`()         { assertEquals("⇐", SubscriptionLogic.bearingToArrow(270f)) }
    @Test fun `bearingToArrow 315 northwest`()    { assertEquals("⇖", SubscriptionLogic.bearingToArrow(315f)) }
    @Test fun `bearingToArrow 22_4 still north`() { assertEquals("⇑", SubscriptionLogic.bearingToArrow(22.4f)) }
    @Test fun `bearingToArrow 22_5 tips northeast`() { assertEquals("⇗", SubscriptionLogic.bearingToArrow(22.5f)) }
    @Test fun `bearingToArrow negative wraps`()   { assertEquals("⇑", SubscriptionLogic.bearingToArrow(-22.4f)) }
    @Test fun `bearingToArrow 360 wraps to north`() { assertEquals("⇑", SubscriptionLogic.bearingToArrow(360f)) }

    // bearingToCompass

    @Test fun `bearingToCompass names the eight directions`() {
        val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        names.forEachIndexed { i, n -> assertEquals(n, SubscriptionLogic.bearingToCompass(i * 45f)) }
    }

    @Test fun `bearingToCompass uses the same sectors as the arrows`() {
        val arrows = listOf("⇑", "⇗", "⇒", "⇘", "⇓", "⇙", "⇐", "⇖")
        val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        var b = -400f
        while (b <= 760f) {
            val i = arrows.indexOf(SubscriptionLogic.bearingToArrow(b))
            assertEquals("bearing $b", names[i], SubscriptionLogic.bearingToCompass(b))
            b += 3.7f
        }
    }

    @Test fun `bearingToCompass edges and wrapping`() {
        assertEquals("N", SubscriptionLogic.bearingToCompass(22.4f))
        assertEquals("NE", SubscriptionLogic.bearingToCompass(22.5f))
        assertEquals("N", SubscriptionLogic.bearingToCompass(-22.4f))
        assertEquals("N", SubscriptionLogic.bearingToCompass(360f))
        assertEquals("NW", SubscriptionLogic.bearingToCompass(-45f))
    }
}
