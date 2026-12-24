package com.gideontek.phonetrack

object SubscriptionLogic {

    const val MIN_TICK_MS = 60_000L
    const val MAX_TICK_MS = 15 * 60_000L

    /**
     * When [sub] is next due: one interval after its last send or its last check, whichever is
     * later. A check that found too little movement uses up the interval, so a phone that stays
     * put takes one fix per interval rather than one per [MIN_TICK_MS].
     */
    fun nextDueAt(sub: Subscription): Long =
        maxOf(sub.lastSentAt, sub.lastCheckedAt) + sub.freqMinutes * 60_000L

    /**
     * Delay until the soonest subscriber is due or expires (the tick after an expiry sends the
     * "subscription ended" text), clamped to [MIN_TICK_MS, MAX_TICK_MS].
     */
    fun nextTickDelay(subs: List<Subscription>, now: Long): Long {
        if (subs.isEmpty()) return MAX_TICK_MS
        return (subs.minOf { minOf(nextDueAt(it), it.expiresAt) } - now).coerceIn(MIN_TICK_MS, MAX_TICK_MS)
    }

    /** True if a location update should be sent.
     *  Always true on first update (lastLat/Lon == 0.0).
     *  Caller computes distanceMeters via Location.distanceBetween. */
    fun shouldSend(lastLat: Double, lastLon: Double, distanceMeters: Float, threshold: Int): Boolean {
        if (lastLat == 0.0 && lastLon == 0.0) return true
        return distanceMeters >= threshold
    }

    /** True if the service should fetch a fix and send updates this tick: the SMS listener
     *  must be enabled and at least one subscriber must be due. */
    fun shouldFetch(smsEnabled: Boolean, dueCount: Int): Boolean = smsEnabled && dueCount > 0

    /**
     * True if [number] may subscribe. Replacing its own active subscription is always allowed;
     * a new one needs fewer than [max] active subscriptions. Expired entries linger in prefs
     * until the service next ticks, so they must not count against the cap.
     */
    fun canAdd(subs: List<Subscription>, number: String, now: Long, max: Int): Boolean {
        val active = subs.filter { it.expiresAt > now }
        if (active.any { PhoneNumber.matches(it.number, number) }) return true
        return active.size < max
    }

    /** Returns subs whose expiresAt <= now. */
    fun expiredSubs(subs: List<Subscription>, now: Long): List<Subscription> =
        subs.filter { it.expiresAt <= now }

    /** Returns subs whose [nextDueAt] has come. */
    fun dueSubs(subs: List<Subscription>, now: Long): List<Subscription> =
        subs.filter { nextDueAt(it) <= now }

    /**
     * [subs] after a fix at [lat], [lon] was compared for the numbers in [checked] and texted to
     * those in [sent]. Only a send moves the stored position, so slow drift still adds up to the
     * threshold. Call it for a successful fix only: a failed one must leave the subscriber due.
     */
    fun recordCheck(
        subs: List<Subscription>, checked: List<String>, sent: List<String>, lat: Double, lon: Double, at: Long
    ): List<Subscription> = subs.map { sub ->
        when {
            sent.any { PhoneNumber.matches(it, sub.number) } ->
                sub.copy(lastLat = lat, lastLon = lon, lastSentAt = at, lastCheckedAt = at)
            checked.any { PhoneNumber.matches(it, sub.number) } -> sub.copy(lastCheckedAt = at)
            else -> sub
        }
    }

    /** Snaps a compass bearing (0–360°) to the nearest of 8 compass letters: N, NE, E, SE, S, SW, W, NW. */
    fun bearingToCompass(bearing: Float): String {
        val b = ((bearing % 360) + 360) % 360
        val index = ((b + 22.5f) / 45f).toInt() % 8
        return arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[index]
    }

    /** Snaps a compass bearing (0–360°) to the nearest of 8 arrow glyphs. */
    fun bearingToArrow(bearing: Float): String {
        val b = ((bearing % 360) + 360) % 360
        val index = ((b + 22.5f) / 45f).toInt() % 8
        return arrayOf("⇑", "⇗", "⇒", "⇘", "⇓", "⇙", "⇐", "⇖")[index]
    }
}
