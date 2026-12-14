package com.example.sms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.domain.ChannelInfo
import com.example.domain.DeliveryOutcome
import com.example.domain.IncomingMessage
import com.example.domain.SendResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

class AndroidSmsTransport(private val context: Context) : SmsTransport {

    private val deliveryReportsFlow = MutableSharedFlow<Pair<String, DeliveryOutcome>>(
        extraBufferCapacity = 64
    )
    override val deliveryReports: Flow<Pair<String, DeliveryOutcome>> = deliveryReportsFlow.asSharedFlow()

    private val incomingMessagesFlow = MutableSharedFlow<IncomingMessage>(
        extraBufferCapacity = 64
    )
    override val incomingMessages: Flow<IncomingMessage> = incomingMessagesFlow.asSharedFlow()

    private val deliveryOutcomes = ConcurrentHashMap<String, DeliveryOutcome>()
    private val pendingSentParts = ConcurrentHashMap<String, Int>()
    private val pendingDeliveredParts = ConcurrentHashMap<String, Int>()
    private val trackingLock = Any()

    private var registered = false

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val trackingId = intent?.getStringExtra(EXTRA_TRACKING_ID) ?: return
            onPartSent(trackingId, resultCode == Activity.RESULT_OK)
        }
    }

    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val trackingId = intent?.getStringExtra(EXTRA_TRACKING_ID) ?: return
            onPartDelivered(trackingId, resultCode == Activity.RESULT_OK)
        }
    }

    private val smsReceivedReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
            val pdus = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
                ?: return
            if (pdus.isEmpty()) return
            val grouped = linkedMapOf<String, StringBuilder>()
            var latestTs = System.currentTimeMillis()
            for (sms in pdus) {
                val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: ""
                grouped.getOrPut(sender) { StringBuilder() }.append(sms.messageBody ?: "")
                if (sms.timestampMillis > 0L) latestTs = sms.timestampMillis
            }
            for ((sender, bodyBuilder) in grouped) {
                val msg = IncomingMessage(
                    id = "sms_rx_${latestTs}_${sender.hashCode().toUInt()}",
                    sender = sender,
                    body = bodyBuilder.toString(),
                    receivedAt = Instant.ofEpochMilli(latestTs).toString()
                )
                incomingMessagesFlow.tryEmit(msg)
            }
        }
    }

    fun register() {
        if (registered) return
        ContextCompat.registerReceiver(
            context,
            sentReceiver,
            IntentFilter(ACTION_SENT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            deliveredReceiver,
            IntentFilter(ACTION_DELIVERED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            smsReceivedReceiver,
            IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
            ContextCompat.RECEIVER_EXPORTED
        )
        registered = true
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.unregisterReceiver(sentReceiver) }
        runCatching { context.unregisterReceiver(deliveredReceiver) }
        runCatching { context.unregisterReceiver(smsReceivedReceiver) }
        registered = false
    }

    private fun onPartSent(trackingId: String, ok: Boolean) {
        synchronized(trackingLock) {
            if (!ok) {
                deliveryOutcomes[trackingId] = DeliveryOutcome.FAILED
                pendingSentParts.remove(trackingId)
                pendingDeliveredParts.remove(trackingId)
                deliveryReportsFlow.tryEmit(trackingId to DeliveryOutcome.FAILED)
                return
            }
            val remaining = (pendingSentParts[trackingId] ?: 1) - 1
            if (remaining <= 0) pendingSentParts.remove(trackingId)
            else pendingSentParts[trackingId] = remaining
        }
    }

    private fun onPartDelivered(trackingId: String, ok: Boolean) {
        synchronized(trackingLock) {
            if (!ok) {
                deliveryOutcomes[trackingId] = DeliveryOutcome.UNDELIVERED
                pendingDeliveredParts.remove(trackingId)
                deliveryReportsFlow.tryEmit(trackingId to DeliveryOutcome.UNDELIVERED)
                return
            }
            val remaining = (pendingDeliveredParts[trackingId] ?: 1) - 1
            if (remaining <= 0) {
                pendingDeliveredParts.remove(trackingId)
                if (deliveryOutcomes[trackingId] != DeliveryOutcome.FAILED) {
                    deliveryOutcomes[trackingId] = DeliveryOutcome.DELIVERED
                    deliveryReportsFlow.tryEmit(trackingId to DeliveryOutcome.DELIVERED)
                }
            } else {
                pendingDeliveredParts[trackingId] = remaining
            }
        }
    }

    private fun smsManager(): SmsManager {
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        return manager ?: @Suppress("DEPRECATION") SmsManager.getDefault()
    }

    override suspend fun send(phone: String, message: String): Boolean = withContext(Dispatchers.IO) {
        if (!hasPermission(Manifest.permission.SEND_SMS)) return@withContext false
        try {
            val manager = smsManager()
            val parts = manager.divideMessage(message)
            if (parts.size > 1) {
                manager.sendMultipartTextMessage(phone, null, parts, null, null)
            } else {
                manager.sendTextMessage(phone, null, message, null, null)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun sendTracked(phone: String, message: String, trackingId: String): SendResult =
        withContext(Dispatchers.IO) {
            if (!hasPermission(Manifest.permission.SEND_SMS)) {
                return@withContext SendResult(accepted = false, trackable = false, error = "SEND_SMS permission not granted")
            }
            try {
                val manager = smsManager()
                val parts = manager.divideMessage(message)
                val partCount = maxOf(parts.size, 1)
                val baseCode = trackingId.hashCode()

                synchronized(trackingLock) {
                    deliveryOutcomes.remove(trackingId)
                    pendingSentParts[trackingId] = partCount
                    pendingDeliveredParts[trackingId] = partCount
                }

                if (parts.size > 1) {
                    val sentIntents = ArrayList<PendingIntent>(parts.size)
                    val deliveredIntents = ArrayList<PendingIntent>(parts.size)
                    for (i in parts.indices) {
                        sentIntents.add(createPendingIntent(ACTION_SENT, trackingId, baseCode + i * 2))
                        deliveredIntents.add(createPendingIntent(ACTION_DELIVERED, trackingId, baseCode + i * 2 + 1))
                    }
                    manager.sendMultipartTextMessage(phone, null, parts, sentIntents, deliveredIntents)
                } else {
                    val sentIntent = createPendingIntent(ACTION_SENT, trackingId, baseCode)
                    val deliveredIntent = createPendingIntent(ACTION_DELIVERED, trackingId, baseCode + 1)
                    manager.sendTextMessage(phone, null, message, sentIntent, deliveredIntent)
                }
                SendResult(accepted = true, trackable = true)
            } catch (e: Exception) {
                synchronized(trackingLock) {
                    deliveryOutcomes.remove(trackingId)
                    pendingSentParts.remove(trackingId)
                    pendingDeliveredParts.remove(trackingId)
                }
                SendResult(accepted = false, trackable = false, error = e.message ?: e.toString())
            }
        }

    override suspend fun pollDelivery(trackingId: String): DeliveryOutcome? =
        deliveryOutcomes[trackingId]

    override suspend fun readInbox(limit: Int): List<IncomingMessage> = withContext(Dispatchers.IO) {
        if (!hasPermission(Manifest.permission.READ_SMS)) return@withContext emptyList()
        val result = mutableListOf<IncomingMessage>()
        try {
            val uri = Telephony.Sms.Inbox.CONTENT_URI
            val projection = arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE
            )
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC LIMIT $limit"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addressIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idIdx) ?: continue
                    val sender = cursor.getString(addressIdx) ?: ""
                    val body = cursor.getString(bodyIdx) ?: ""
                    val date = cursor.getLong(dateIdx)
                    result.add(
                        IncomingMessage(
                            id = "sms_$id",
                            sender = sender,
                            body = body,
                            receivedAt = Instant.ofEpochMilli(date).toString()
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return@withContext emptyList()
        }
        result
    }

    override suspend fun channelInfo(): ChannelInfo {
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val sendGranted = hasPermission(Manifest.permission.SEND_SMS)
        val readGranted = hasPermission(Manifest.permission.READ_SMS)

        var simState: String? = null
        var operator: String? = null
        var phoneType: String? = null
        var subscriptionId: Int? = null

        if (telephony != null) {
            simState = when (telephony.simState) {
                TelephonyManager.SIM_STATE_READY -> "ready"
                TelephonyManager.SIM_STATE_ABSENT -> "absent"
                TelephonyManager.SIM_STATE_PIN_REQUIRED -> "pin_required"
                TelephonyManager.SIM_STATE_PUK_REQUIRED -> "puk_required"
                TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "network_locked"
                else -> "unknown"
            }
            operator = telephony.networkOperatorName?.takeIf { it.isNotBlank() }
                ?: telephony.simOperatorName?.takeIf { it.isNotBlank() }
            phoneType = when (telephony.phoneType) {
                TelephonyManager.PHONE_TYPE_GSM -> "gsm"
                TelephonyManager.PHONE_TYPE_CDMA -> "cdma"
                TelephonyManager.PHONE_TYPE_SIP -> "sip"
                else -> "none"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                subscriptionId = runCatching { telephony.subscriptionId }.getOrNull()
            }
        }

        val ready = sendGranted && telephony != null
        return ChannelInfo(
            transport = "android",
            ready = ready,
            detail = if (ready) "Android SmsManager" else "Telephony or SEND_SMS permission unavailable",
            model = Build.MODEL,
            hasTelephony = telephony != null,
            sendSmsGranted = sendGranted,
            readSmsGranted = readGranted,
            simState = simState,
            operator = operator,
            phoneType = phoneType,
            subscriptionId = subscriptionId
        )
    }

    private fun createPendingIntent(action: String, trackingId: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_TRACKING_ID, trackingId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val ACTION_SENT = "com.example.opensms.SMS_SENT"
        private const val ACTION_DELIVERED = "com.example.opensms.SMS_DELIVERED"
        private const val EXTRA_TRACKING_ID = "trackingId"
    }
}
