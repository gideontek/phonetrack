package com.gideontek.phonetrack

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun lockedOutMessage(remainingMs: Long) =
    "Too many incorrect attempts. Try again in ${PinLockout.formatRemaining(remainingMs)}."

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs: SharedPreferences = Prefs.of(app)

    private val _enabled = MutableStateFlow(Prefs.smsEnabled(app))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _keyword = MutableStateFlow(
        Prefs.keyword(app) ?: SmsLimits.DEFAULT_KEYWORD
    )
    val keyword: StateFlow<String> = _keyword.asStateFlow()

    private val _pinSet = MutableStateFlow(PinStore.isSet(app))
    val pinSet: StateFlow<Boolean> = _pinSet.asStateFlow()

    // Starts locked whenever a PIN has been set; resets on every process start.
    private val _isLocked = MutableStateFlow(PinStore.isSet(app))
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    // The owner chose to skip the Main-screen nudge to allow notifications. "Restore default
    // settings" clears it so the nudge shows again.
    private val _notificationsPromptSkipped =
        MutableStateFlow(prefs.getBoolean(Prefs.NOTIFICATIONS_SKIPPED, false))
    val notificationsPromptSkipped: StateFlow<Boolean> = _notificationsPromptSkipped.asStateFlow()

    private val _replyOptions = MutableStateFlow(ReplyOptionsStore.read(app))
    val replyOptions: StateFlow<ReplyOptions> = _replyOptions.asStateFlow()

    private val _approvalEntries = MutableStateFlow(ApprovalStore.getAll(app))
    val approvalEntries: StateFlow<List<ApprovalEntry>> = _approvalEntries.asStateFlow()

    private val _rateLimitPerHour = MutableStateFlow(readRateLimit())
    val rateLimitPerHour: StateFlow<Int> = _rateLimitPerHour.asStateFlow()

    private val _maxSubscriptions = MutableStateFlow(Prefs.maxSubscriptions(app))
    val maxSubscriptions: StateFlow<Int> = _maxSubscriptions.asStateFlow()

    private val _lowBatteryPct = MutableStateFlow(Prefs.lowBatteryPct(app))
    val lowBatteryPct: StateFlow<Int> = _lowBatteryPct.asStateFlow()

    private val _subscriptions = MutableStateFlow(SubscriptionManager.getAll(app))
    val subscriptions: StateFlow<List<Subscription>> = _subscriptions.asStateFlow()

    // Timestamps of the most recent inbound SMS request / outbound SMS reply, written by
    // SmsReceiver and SmsSender respectively. Drives the live StreamStatusIndicator state
    // via StreamActivityLogic — see MainScreen.
    private val _lastReceiveAt = MutableStateFlow(prefs.getLong(Prefs.LAST_RECEIVE_AT, 0L))
    val lastReceiveAt: StateFlow<Long> = _lastReceiveAt.asStateFlow()

    private val _lastSendAt = MutableStateFlow(prefs.getLong(Prefs.LAST_SEND_AT, 0L))
    val lastSendAt: StateFlow<Long> = _lastSendAt.asStateFlow()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && key.startsWith(ReplyOptionsStore.KEY_PREFIX)) {
            _replyOptions.value = ReplyOptionsStore.read(app)
        }
        when (key) {
            Prefs.SMS_ENABLED -> _enabled.value = Prefs.smsEnabled(app)
            Prefs.SMS_KEYWORD -> _keyword.value =
                Prefs.keyword(app) ?: SmsLimits.DEFAULT_KEYWORD
            PinStore.HASH_KEY, PinStore.LEGACY_KEY -> _pinSet.value = PinStore.isSet(app)
            ApprovalStore.PREFS_KEY -> _approvalEntries.value = ApprovalStore.getAll(app)
            Prefs.RATE_LIMIT_PER_HOUR -> _rateLimitPerHour.value = readRateLimit()
            Prefs.MAX_SUBSCRIPTIONS -> _maxSubscriptions.value = Prefs.maxSubscriptions(app)
            Prefs.LOW_BATTERY_PCT -> _lowBatteryPct.value = Prefs.lowBatteryPct(app)
            SubscriptionManager.PREFS_KEY -> _subscriptions.value = SubscriptionManager.getAll(app)
            Prefs.LAST_RECEIVE_AT -> _lastReceiveAt.value = prefs.getLong(Prefs.LAST_RECEIVE_AT, 0L)
            Prefs.LAST_SEND_AT -> _lastSendAt.value = prefs.getLong(Prefs.LAST_SEND_AT, 0L)
            Prefs.NOTIFICATIONS_SKIPPED -> _notificationsPromptSkipped.value =
                prefs.getBoolean(Prefs.NOTIFICATIONS_SKIPPED, false)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        // Registered first so the migration's writes refresh the flows above.
        PrefsMigration.run(app)
        // Drop pending numbers that haven't contacted us in a month.
        ApprovalStore.prune(app)
        // The "start on boot" setting was removed: the listener state is persisted and simply
        // restored after a reboot. Drop the stale key left behind by older versions.
        if (prefs.contains("auto_start_on_boot")) {
            prefs.edit().remove("auto_start_on_boot").apply()
        }
    }

    // What the receiver enforces, shown within the range the steppers can set.
    private fun readRateLimit(): Int = LimitSteps.clampRate(Prefs.rateLimitPerHour(getApplication()))

    fun setLowBatteryPct(value: Int) {
        val v = SmsLimits.coerceLowBattery(value)
        _lowBatteryPct.value = v
        prefs.edit().putInt(Prefs.LOW_BATTERY_PCT, v).apply()
    }

    fun setRateLimitPerHour(value: Int) {
        val v = LimitSteps.clampRate(value)
        _rateLimitPerHour.value = v
        prefs.edit().putInt(Prefs.RATE_LIMIT_PER_HOUR, v).apply()
    }

    fun setMaxSubscriptions(value: Int) {
        val v = LimitSteps.clampSubscriptions(value)
        _maxSubscriptions.value = v
        prefs.edit().putInt(Prefs.MAX_SUBSCRIPTIONS, v).apply()
    }

    fun skipNotificationsPrompt() {
        _notificationsPromptSkipped.value = true
        prefs.edit().putBoolean(Prefs.NOTIFICATIONS_SKIPPED, true).apply()
    }

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean(Prefs.SMS_ENABLED, value).apply()
    }

    fun setKeyword(value: String) {
        val clean = SmsLimits.sanitizeKeyword(value)
        _keyword.value = clean
        prefs.edit().putString(Prefs.SMS_KEYWORD, clean).apply()
    }

    /** Saves what location replies contain (a set with no location part gets the map link added). */
    fun setReplyOptions(options: ReplyOptions) {
        ReplyOptionsStore.write(getApplication(), options)
        _replyOptions.value = options.normalized()
    }

    /**
     * Puts the keyword, the reply contents (with the link style and the movement choices) and both
     * limits and the low-battery alert back to their defaults, and brings back the skipped
     * notifications nudge. The PIN, SMS
     * listening, approvals and subscriptions are untouched.
     */
    fun resetSettings() {
        _notificationsPromptSkipped.value = false
        prefs.edit().remove(Prefs.NOTIFICATIONS_SKIPPED).apply()
        setKeyword(SmsLimits.DEFAULT_KEYWORD)
        setReplyOptions(ReplyOptions.DEFAULT)
        setRateLimitPerHour(SmsLimits.DEFAULT_RATE_LIMIT_PER_HOUR)
        setMaxSubscriptions(SmsLimits.DEFAULT_MAX_SUBSCRIPTIONS)
        setLowBatteryPct(SmsLimits.DEFAULT_LOW_BATTERY_PCT)
    }

    /** Save a new PIN and leave the session unlocked. */
    fun setPin(pin: String) {
        PinStore.set(getApplication(), pin)
        _pinSet.value = true
        _isLocked.value = false
    }

    /**
     * Unlocks if [entered] matches the stored PIN. Wrong guesses are counted and trigger
     * escalating lockouts (see [PinLockout]); the result says which happened.
     */
    fun unlock(entered: String): PinResult {
        val result = PinStore.verify(getApplication(), entered)
        if (result is PinResult.Success) _isLocked.value = false
        return result
    }

    /** Milliseconds until a PIN guess is accepted again, or 0 if guessing is allowed now. */
    fun pinLockRemainingMs(): Long = PinStore.lockRemainingMs(getApplication())

    fun lock() {
        _isLocked.value = true
    }

    /** Clears the stored PIN, leaving settings permanently unlocked until a new PIN is set. */
    fun removePin() {
        PinStore.remove(getApplication())
        _pinSet.value = false
        _isLocked.value = false
    }

    fun setNumberState(number: String, state: ApprovalState) {
        ApprovalStore.setState(getApplication(), number, state)
        _approvalEntries.value = ApprovalStore.getAll(getApplication())
        PendingAlerts.refresh(getApplication())
    }

    /**
     * Debug-only: simulates a receive/send event pair so the real [StreamActivityLogic]
     * window (and decay) can be previewed without a real SMS. Writes through the same
     * prefs keys SmsReceiver/SmsSender use, so the UI reacts exactly as it would in
     * production — see the tap-to-cycle on the status circle in StatusCard (BuildConfig.DEBUG only).
     */
    fun debugSimulateStream(target: StreamState) {
        val now = System.currentTimeMillis()
        val past = 0L
        prefs.edit()
            .putLong(Prefs.LAST_RECEIVE_AT, if (target.receivesInbound) now else past)
            .putLong(Prefs.LAST_SEND_AT, if (target.sendsOutbound) now else past)
            .apply()
    }

    fun cancelSubscription(number: String) {
        val ctx = getApplication<Application>()
        SmsSender.sendSubscriptionCancelled(ctx, number)
        SubscriptionManager.remove(ctx, number)
        _subscriptions.value = SubscriptionManager.getAll(ctx)
    }

    override fun onCleared() {
        super.onCleared()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
    }
}
