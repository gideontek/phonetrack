package com.gideontek.phonetrack.phase

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.gideontek.phonetrack.support.Phase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "requester" half of the two-phone scenarios (`scripts/e2e/phones`): texts [body] to [to] from this
 * phone's real SIM and waits until the radio accepted every part. Run with
 * `am instrument -e phase send-sms -e to <number> -e body <text>`. Skipped in a plain test run.
 */
class PhoneSenderPhaseTest {

    @Test
    fun sendsTheText() {
        Phase.require("send-sms")
        val args = InstrumentationRegistry.getArguments()
        val to = args.getString("to")
        val body = args.getString("body")
        assertNotNull("pass -e to <number>", to)
        assertNotNull("pass -e body <text>", body)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sms = context.getSystemService(SmsManager::class.java)
        val parts = sms.divideMessage(body)
        val action = "${context.packageName}.PHONE_SENDER_SENT"
        val latch = CountDownLatch(parts.size)
        val firstFailure = AtomicInteger(Int.MIN_VALUE)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (resultCode != android.app.Activity.RESULT_OK) firstFailure.compareAndSet(Int.MIN_VALUE, resultCode)
                latch.countDown()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList<PendingIntent>(parts.size)
            for (n in parts.indices) {
                sent += PendingIntent.getBroadcast(
                    context, n, Intent(action).setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
            if (parts.size == 1) sms.sendTextMessage(to, null, body, sent[0], null)
            else sms.sendMultipartTextMessage(to, null, parts, sent, null)
            assertTrue("the radio did not report the SMS as sent within 60 s", latch.await(60, TimeUnit.SECONDS))
            assertEquals("SMS send failed (SmsManager result code)", Int.MIN_VALUE, firstFailure.get())
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
