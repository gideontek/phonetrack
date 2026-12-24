package com.gideontek.phonetrack

import android.content.Context
import android.content.SharedPreferences

/**
 * The app's one SharedPreferences file, and the settings read or written from more than one
 * place. Keys that belong to a single store (approvals, rates, PIN, reply options,
 * subscriptions) are declared in that store.
 */
object Prefs {
    private const val FILE = "phonetrack_prefs"

    const val SMS_ENABLED = "sms_enabled"
    const val SMS_KEYWORD = "sms_keyword"
    const val RATE_LIMIT_PER_HOUR = "rate_limit_per_hour"
    const val MAX_SUBSCRIPTIONS = "max_subscriptions"
    const val LOW_BATTERY_PCT = "low_battery_alert_pct"
    const val NOTIFICATIONS_SKIPPED = "notif_prompt_skipped"
    const val LAST_RECEIVE_AT = "last_receive_at"
    const val LAST_SEND_AT = "last_send_at"

    fun of(ctx: Context): SharedPreferences = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun smsEnabled(ctx: Context): Boolean = of(ctx).getBoolean(SMS_ENABLED, false)

    /** As stored: may be blank. Callers decide what a null means. */
    fun keyword(ctx: Context): String? = of(ctx).getString(SMS_KEYWORD, SmsLimits.DEFAULT_KEYWORD)

    fun rateLimitPerHour(ctx: Context): Int = SmsLimits.coerceRateLimit(
        of(ctx).getInt(RATE_LIMIT_PER_HOUR, SmsLimits.DEFAULT_RATE_LIMIT_PER_HOUR)
    )

    fun maxSubscriptions(ctx: Context): Int = SmsLimits.coerceMaxSubscriptions(
        of(ctx).getInt(MAX_SUBSCRIPTIONS, SmsLimits.DEFAULT_MAX_SUBSCRIPTIONS)
    )

    fun lowBatteryPct(ctx: Context): Int = SmsLimits.coerceLowBattery(
        of(ctx).getInt(LOW_BATTERY_PCT, SmsLimits.DEFAULT_LOW_BATTERY_PCT)
    )

    /** Records now as the time of the last accepted command. */
    fun stampReceived(ctx: Context) = stamp(ctx, LAST_RECEIVE_AT)

    /** Records now as the time of the last SMS sent. */
    fun stampSent(ctx: Context) = stamp(ctx, LAST_SEND_AT)

    private fun stamp(ctx: Context, key: String) =
        of(ctx).edit().putLong(key, System.currentTimeMillis()).apply()
}
