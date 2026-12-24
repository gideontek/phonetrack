package com.gideontek.phonetrack

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat

/**
 * Foreground service that acquires a single location fix and sends it via SMS to everyone
 * waiting for it. Requests that arrive while a fetch is pending share that fetch; each sender
 * gets exactly one reply, and an error once their own [FixWaiters.WINDOW_MS] is up. The service
 * stops when nobody is waiting.
 *
 * If location services are disabled when the request arrives, the service posts a
 * high-priority notification to the user (with a countdown chrono) and waits up to
 * that long for the user to re-enable location services. If services come back on
 * within that window the location is acquired and sent immediately; otherwise the
 * standard timeout-failure SMS is sent.
 */
class SmsLocationService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 42
        private const val ALERT_NOTIFICATION_ID = 43
        private const val CHANNEL_ID = "sms_location"
        private const val ALERT_CHANNEL_ID = "sms_location_alert"
    }

    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null
    private val handler = Handler(Looper.getMainLooper())

    // Everyone waiting for a reply; deadlines are on the SystemClock.uptimeMillis() clock
    private var waiters: List<FixWaiter> = emptyList()
    private var lastStartId = 0
    private val timeoutRunnable = Runnable { replyToExpired() }

    // Held while waiting for the user to enable location services
    private var providerChangeReceiver: BroadcastReceiver? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val sender = intent?.getStringExtra("sender") ?: run {
            stopIfNobodyWaits()
            return START_NOT_STICKY
        }
        val before = waiters
        waiters = FixWaiters.join(waiters, sender, SystemClock.uptimeMillis())
        // Callers (SmsReceiver) must verify LocationPermission.canStartLocationService()
        // *before* calling startForegroundService() for this class. This service declares
        // foregroundServiceType="location", and startForeground() must be called immediately
        // once started this way (skipping it, or calling it without the permissions held, both
        // crash the process on Android 14+ / targetSdk 35 — one via SecurityException, the
        // other via ForegroundServiceDidNotStartInTimeException) — so the check can't safely
        // live here; it has to gate the startForegroundService() call itself.
        //
        // Backstop for anything that check misses (permission revoked between the check and
        // here, other ineligible-state rules): a SecurityException from startForeground()
        // would otherwise kill the process, and with it every later incoming command.
        try {
            startForeground(NOTIFICATION_ID, buildForegroundNotification())
            HostAlerts.clearLocationPermissionNeeded(this)
        } catch (e: SecurityException) {
            Log.w("SmsLocationService", "Cannot start as a location foreground service", e)
            replyToAll { SmsSender.sendPermissionError(this, it) }
            HostAlerts.locationPermissionNeeded(this, sender)
            return START_NOT_STICKY
        }
        fetchAndSend(sender, joined = waiters != before)
        return START_NOT_STICKY
    }

    private fun fetchAndSend(sender: String, joined: Boolean) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // Defense in depth only — callers are expected to have already checked this
            // before starting the service (see the note in onStartCommand above).
            replyToAll { SmsSender.sendPermissionError(this, it) }
            HostAlerts.locationPermissionNeeded(this, sender)
            return
        }

        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val providersAvailable =
            locationManager!!.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            locationManager!!.isProviderEnabled(LocationManager.NETWORK_PROVIDER)

        scheduleTimeout()
        if (!providersAvailable) {
            waitForLocationServices(alert = joined)
        } else if (locationListener == null) {
            startLocationRequest()
        } // else: the fetch in progress answers this sender too
    }

    private fun scheduleTimeout() {
        handler.removeCallbacks(timeoutRunnable)
        FixWaiters.nextDeadline(waiters)?.let { handler.postAtTime(timeoutRunnable, it) }
    }

    /** Sends the error to those whose time is up; the fetch goes on for anyone who asked later. */
    private fun replyToExpired() {
        val (expired, waiting) = FixWaiters.expire(waiters, SystemClock.uptimeMillis())
        waiters = waiting
        val servicesOff = providerChangeReceiver != null
        expired.forEach {
            if (servicesOff) SmsSender.sendServicesDisabledError(this, it.sender)
            else SmsSender.sendTimeoutError(this, it.sender)
        }
        scheduleTimeout()
        if (servicesOff && waiting.isNotEmpty()) postAlertNotification(silent = true)
        stopIfNobodyWaits()
    }

    /** Ends the fetch with one [reply] to everyone waiting. */
    private fun replyToAll(reply: (String) -> Unit) {
        val served = waiters
        waiters = emptyList()
        served.forEach { reply(it.sender) }
        stopIfNobodyWaits()
    }

    /**
     * Ends the fetch and stops the service, unless someone is waiting. Stopping by start id leaves
     * the service up if another request has been sent to it but not delivered yet; a plain
     * stopSelf() would lose that request.
     */
    private fun stopIfNobodyWaits() {
        if (waiters.isNotEmpty()) return
        handler.removeCallbacks(timeoutRunnable)
        cancelLocationRequest()
        stopWaitingForServices()
        stopSelf(lastStartId)
    }

    private fun cancelLocationRequest() {
        locationListener?.let { locationManager?.removeUpdates(it) }
        locationListener = null
    }

    private fun stopWaitingForServices() {
        unregisterProviderReceiver()
        dismissAlertNotification()
    }

    /**
     * Location services are currently off. Post a prominent notification so the user knows how
     * long they have to re-enable them before the request fails. [alert] is false when a sender who
     * is already waiting asks again.
     */
    private fun waitForLocationServices(alert: Boolean) {
        if (alert || providerChangeReceiver == null) postAlertNotification()
        if (providerChangeReceiver != null) return
        cancelLocationRequest() // services went off during a fetch; it restarts when they are back

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    lm.isLocationEnabled
                } else {
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                }
                if (enabled) startLocationRequest()
            }
        }
        providerChangeReceiver = receiver
        registerReceiver(receiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
    }

    // ACCESS_FINE_LOCATION is verified in fetchAndSend() before this can be reached
    @SuppressLint("MissingPermission")
    private fun startLocationRequest() {
        if (locationManager == null) {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        }

        if (providerChangeReceiver != null) {
            stopWaitingForServices()
            waiters = FixWaiters.renew(waiters, SystemClock.uptimeMillis())
            scheduleTimeout()
        }

        locationListener = LocationListener { location ->
            val battery = DeviceStatus.battery(this)
            replyToAll { sender ->
                SmsSender.sendOneShotLocation(this, sender, location, battery)
                // Seed subscription tracking so the first periodic update has a meaningful delta.
                if (SubscriptionManager.getFor(this, sender) != null) {
                    SubscriptionManager.updateTracking(this, sender, location.latitude, location.longitude, System.currentTimeMillis())
                }
            }
        }

        val provider = when {
            locationManager!!.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            locationManager!!.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            else -> {
                replyToAll { SmsSender.sendNoProviderError(this, it) }
                return
            }
        }

        @Suppress("DEPRECATION") // requestSingleUpdate deprecated at API 30; acceptable for MVP
        locationManager!!.requestSingleUpdate(provider, locationListener!!, Looper.getMainLooper())
    }

    // -------------------------------------------------------------------------
    // Notification helpers
    // -------------------------------------------------------------------------

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_reply_name),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.channel_alert_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.channel_alert_desc)
            }
        )
    }

    private fun buildForegroundNotification(): Notification {
        ensureChannels()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_fetching_title))
            .setSmallIcon(R.drawable.ic_stat_phonetrack)
            .setContentIntent(NotificationSupport.openApp(this))
            .build()
    }

    /** Names the requester when there is one, else how many wait; counts down to the first deadline. */
    private fun postAlertNotification(silent: Boolean = false) {
        // POST_NOTIFICATIONS runtime permission is required on Android 13+
        if (!NotificationSupport.canPost(this)) return

        val deadline = FixWaiters.nextDeadline(waiters) ?: return
        val title = waiters.singleOrNull()?.let { getString(R.string.notif_alert_title, it.sender) }
            ?: getString(R.string.notif_alert_title_many, waiters.size)

        ensureChannels()
        // On a secure lock screen only this version shows, without the requester's number.
        val publicVersion = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_alert_public_title))
            .setSmallIcon(R.drawable.ic_stat_phonetrack)
            .build()
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(getString(R.string.notif_alert_text))
            .setSmallIcon(R.drawable.ic_stat_phonetrack)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            // Countdown chrono: setWhen to the deadline, then enable countdown mode
            .setWhen(System.currentTimeMillis() + deadline - SystemClock.uptimeMillis())
            .setOnlyAlertOnce(silent)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        getSystemService(NotificationManager::class.java).notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun dismissAlertNotification() {
        getSystemService(NotificationManager::class.java).cancel(ALERT_NOTIFICATION_ID)
    }

    private fun unregisterProviderReceiver() {
        providerChangeReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: IllegalArgumentException) {
                // already unregistered
            }
            providerChangeReceiver = null
        }
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopWaitingForServices()
        cancelLocationRequest()
        super.onDestroy()
    }
}
