package com.gideontek.phonetrack.protocol

import android.os.SystemClock
import com.gideontek.phonetrack.PhoneNumber
import com.gideontek.phonetrack.Subscription
import com.gideontek.phonetrack.SubscriptionManager
import com.gideontek.phonetrack.support.Scenario
import com.gideontek.phonetrack.support.Shell
import com.gideontek.phonetrack.support.TestState
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The periodic service's interval check, with a subscription seeded as already due (default 200 m,
 * 15 min). The GPS is fixed at 37.7749, -122.4194; 0.001 degrees of latitude is about 111 m.
 */
class SubscriptionCheckTest {
    @get:Rule
    val rules = Scenario.rules(mockLocation = true)

    private val twentyMinutesAgo = System.currentTimeMillis() - 20 * 60_000L

    private fun dueSubscription(s: Scenario, lastLat: Double): Subscription =
        TestState.subscription(PhoneNumber.normalize(s.me), now = twentyMinutesAgo, expiresInMs = 4 * 3_600_000L)
            .copy(lastLat = lastLat, lastLon = -122.4194)

    private fun stored() = TestState.subscriptions().single()

    /** Starts the service, or makes the running one tick at once. */
    private fun tick(s: Scenario) = SubscriptionManager.ensureServiceRunning(s.context)

    private fun awaitCheck(after: Long): Subscription {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (stored().lastCheckedAt <= after && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        assertTrue("no check was recorded", stored().lastCheckedAt > after)
        return stored()
    }

    @Test
    fun aDueSubscriberWhoBarelyMovedIsCheckedOnceAndNotTexted() {
        val s = Scenario().ready()
        val seeded = dueSubscription(s, lastLat = 37.7739)
        TestState.seedSubscriptions(seeded)
        tick(s)
        val checked = awaitCheck(after = twentyMinutesAgo)
        assertEquals("only the check time changes", seeded.copy(lastCheckedAt = checked.lastCheckedAt), checked)

        tick(s) // no longer due, so this tick takes no fix
        s.assertSilent()
        assertEquals(checked, stored())
    }

    @Test
    fun aDueSubscriberWhoMovedFarEnoughIsTextedAndTheNewPositionStored() {
        val s = Scenario().ready()
        TestState.seedSubscriptions(dueSubscription(s, lastLat = 37.7709))
        tick(s)
        // The arrow makes the text too long for one SMS, so the map link goes out in a second one.
        val replies = s.replies(expect = 2)
        assertEquals(replies.toString(), 1, replies.count { it.contains("mlat=37.7749") })
        val sub = stored()
        assertEquals(37.7749, sub.lastLat, 0.00001)
        assertTrue(sub.lastSentAt > twentyMinutesAgo)
        assertEquals(sub.lastSentAt, sub.lastCheckedAt)
    }

    @Test
    fun aFailedFixDoesNotCountAsACheck() {
        val s = Scenario().ready()
        val seeded = dueSubscription(s, lastLat = 37.7749)
        TestState.seedSubscriptions(seeded)
        try {
            Shell.run("cmd location set-location-enabled false")
            Shell.run("settings put secure location_mode 0")
            SystemClock.sleep(500)
            tick(s)
            s.assertSilent()
            assertEquals(seeded, stored())
        } finally {
            Shell.run("cmd location set-location-enabled true")
            Shell.run("settings put secure location_mode 3")
        }
        SystemClock.sleep(500)
        tick(s) // still due: the retry does the check
        awaitCheck(after = twentyMinutesAgo)
    }

    @Test
    fun aSubscriptionStoredBeforeCheckTimesExistedIsReadAndChecked() {
        val s = Scenario().ready()
        TestState.seedSubscriptions(dueSubscription(s, lastLat = 37.7749))
        val old = JSONArray(TestState.prefs.getString("subscriptions_list", "[]"))
        old.getJSONObject(0).remove("lastCheckedAt")
        TestState.prefs.edit().putString("subscriptions_list", old.toString()).commit()
        assertEquals("falls back to the last send", twentyMinutesAgo, stored().lastCheckedAt)
        tick(s)
        assertEquals(twentyMinutesAgo, awaitCheck(after = twentyMinutesAgo).lastSentAt)
    }
}
