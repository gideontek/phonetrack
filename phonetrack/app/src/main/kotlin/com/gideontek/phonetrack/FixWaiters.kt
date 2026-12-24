package com.gideontek.phonetrack

/** Someone waiting for the location fetch in progress. [deadlineMs] is when they are told it failed. */
data class FixWaiter(val sender: String, val deadlineMs: Long)

/**
 * Pure rules for the people [SmsLocationService] is fetching a location for. Requests share one
 * fetch, but each keeps their own time limit: someone who joins late still gets a full [WINDOW_MS]
 * rather than the seconds left of the first request's. Times are on any one clock.
 */
object FixWaiters {

    /** How long a requester waits before getting an error reply. */
    const val WINDOW_MS = 60_000L

    /**
     * Adds [sender]. Someone already waiting (under any spelling of their number) is not added
     * again and keeps their deadline, so repeating a request can't postpone the answer.
     */
    fun join(waiters: List<FixWaiter>, sender: String, now: Long): List<FixWaiter> =
        if (waiters.any { PhoneNumber.matches(it.sender, sender) }) waiters
        else waiters + FixWaiter(sender, now + WINDOW_MS)

    /** Everyone gets a full window again: location services just came on, so the real fetch starts now. */
    fun renew(waiters: List<FixWaiter>, now: Long): List<FixWaiter> =
        waiters.map { it.copy(deadlineMs = now + WINDOW_MS) }

    /** Splits into those whose time is up and those still waiting. */
    fun expire(waiters: List<FixWaiter>, now: Long): Pair<List<FixWaiter>, List<FixWaiter>> =
        waiters.partition { it.deadlineMs <= now }

    /** The first deadline to come up, or null if nobody is waiting. */
    fun nextDeadline(waiters: List<FixWaiter>): Long? = waiters.minOfOrNull { it.deadlineMs }
}
