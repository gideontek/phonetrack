package com.gideontek.phonetrack.protocol

import android.app.Notification
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import com.gideontek.phonetrack.PhoneNumber
import com.gideontek.phonetrack.support.Loopback
import com.gideontek.phonetrack.support.Notifications
import com.gideontek.phonetrack.support.Scenario
import com.gideontek.phonetrack.support.Shell
import com.gideontek.phonetrack.support.TestState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Location requests that arrive while another one is still waiting: everyone gets exactly one reply.
 * The mocked GPS stays silent until the test calls [reportFix], so the requests really overlap.
 */
class ConcurrentRequestsTest {
    @get:Rule
    val rules = Scenario.rules(mockLocation = true, reportFixes = false)

    private val other = "+15550002222"
    private val alertId = 43
    private val service = "com.gideontek.phonetrack.SmsLocationService"

    private fun readyForBoth() = Scenario().apply {
        ready()
        val now = System.currentTimeMillis()
        TestState.seedApprovals(Triple(me, "APPROVED", now), Triple(other, "APPROVED", now))
    }

    private fun reportFix(context: Context) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.setTestProviderLocation(LocationManager.GPS_PROVIDER, Location(LocationManager.GPS_PROVIDER).also {
            it.latitude = 37.7749
            it.longitude = -122.4194
            it.accuracy = 5f
            it.time = System.currentTimeMillis()
            it.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    /** Waits for [expect] replies, lets any extra one show up, and checks the service ended with nobody waiting. */
    private fun repliesSince(baseline: Long, expect: Int, timeoutMs: Long = 10_000): List<Pair<String, String>> {
        waitUntil(timeoutMs) { Loopback.sent(baseline).size >= expect }
        Loopback.lastId()
        assertTrue("the service should stop once everyone is answered", waitUntil(5_000) { !Notifications.serviceRunning(service) })
        return Loopback.sent(baseline)
    }

    private fun assertOneEach(sent: List<Pair<String, String>>, text: String, vararg numbers: String) {
        for (number in numbers) {
            val toNumber = sent.filter { PhoneNumber.matches(it.first, number) }
            assertEquals("replies to $number, of $sent", 1, toNumber.size)
            assertTrue("reply to $number: ${toNumber[0].second}", toNumber[0].second.contains(text))
        }
        assertEquals("no other replies, got $sent", numbers.size, sent.size)
    }

    @Test
    fun twoPeopleWaitingForOneFixBothGetIt() {
        val s = readyForBoth()
        val baseline = Loopback.lastId()
        s.send("phonetrack")
        s.send("phonetrack", from = other)
        SystemClock.sleep(1_500)
        assertEquals("nothing to send before the fix", emptyList<Any>(), Loopback.sent(baseline))
        reportFix(s.context)
        assertOneEach(repliesSince(baseline, 2), "mlat=37.7749", s.me, other)
    }

    @Test
    fun theSamePersonAskingTwiceGetsOneReply() {
        val s = readyForBoth()
        val baseline = Loopback.lastId()
        s.send("phonetrack")
        s.send("phonetrack", from = s.me.filter { it.isDigit() }.takeLast(10)) // same number without the country code
        SystemClock.sleep(1_500)
        reportFix(s.context)
        assertOneEach(repliesSince(baseline, 1), "mlat=37.7749", s.me)
    }

    @Test
    fun everySubscriberWaitingHasTrackingSeeded() {
        val s = readyForBoth()
        TestState.seedSubscriptions(TestState.subscription(PhoneNumber.normalize(s.me)), TestState.subscription(other))
        val baseline = Loopback.lastId()
        s.send("phonetrack")
        s.send("phonetrack", from = other)
        SystemClock.sleep(1_500)
        reportFix(s.context)
        assertOneEach(repliesSince(baseline, 2), "mlat=37.7749", s.me, other)
        assertEquals(listOf(37.7749, 37.7749), TestState.subscriptions().map { it.lastLat })
    }

    @Test
    fun twoPeopleWaitingForLocationServicesBothGetTheFix() {
        val s = readyForBoth()
        val baseline = Loopback.lastId()
        withLocationServicesOff {
            s.send("phonetrack")
            s.send("phonetrack", from = other)
            assertNotNull(Notifications.await(alertId))
            SystemClock.sleep(1_000)
        }
        assertTrue("the alert goes away once location is on", Notifications.awaitGone(alertId))
        SystemClock.sleep(1_000)
        reportFix(s.context)
        assertOneEach(repliesSince(baseline, 2), "mlat=37.7749", s.me, other)
    }

    @Test
    fun theLocationServicesAlertCountsTheRequests() {
        val s = readyForBoth()
        withLocationServicesOff {
            s.send("phonetrack")
            val one = "Location request from ${s.me}"
            assertEquals(one, Notifications.awaitWhere(alertId) { it.title == one }.title)
            s.send("phonetrack", from = other)
            assertEquals("2 location requests", Notifications.awaitWhere(alertId) { it.title.startsWith("2") }.title)
            val public = Notifications.raw(alertId)!!.notification.publicVersion.extras
            assertEquals("Location request", public.getCharSequence(Notification.EXTRA_TITLE).toString())
        }
    }

    /** Takes over a minute: the real time limit. The second person's limit runs from their own request. */
    @Test
    fun withoutAFixEveryoneIsToldWhenTheirOwnMinuteIsUp() {
        val s = readyForBoth()
        val baseline = Loopback.lastId()
        s.send("phonetrack")
        SystemClock.sleep(8_000)
        s.send("phonetrack", from = other)
        assertTrue("the first requester is told", waitUntil(60_000) { Loopback.sent(baseline).isNotEmpty() })
        assertOneEach(Loopback.sent(baseline), "Location unavailable (timeout)", s.me)
        assertOneEach(repliesSince(baseline, 2, timeoutMs = 15_000), "Location unavailable (timeout)", s.me, other)
    }

    /** Takes over a minute, like the one above, with location services left off. */
    @Test
    fun withLocationServicesLeftOffEveryoneIsTold() {
        val s = readyForBoth()
        val baseline = Loopback.lastId()
        withLocationServicesOff {
            s.send("phonetrack")
            SystemClock.sleep(8_000)
            s.send("phonetrack", from = other)
            assertOneEach(repliesSince(baseline, 2, timeoutMs = 75_000), "Location unavailable (services disabled)", s.me, other)
            assertTrue("the alert goes away", Notifications.awaitGone(alertId))
        }
    }

    private fun withLocationServicesOff(block: () -> Unit) {
        locationServices(false)
        try {
            block()
        } finally {
            locationServices(true)
        }
    }

    private fun locationServices(on: Boolean) {
        Shell.run("cmd location set-location-enabled $on")
        Shell.run("settings put secure location_mode ${if (on) 3 else 0}")
        SystemClock.sleep(500)
    }
}
