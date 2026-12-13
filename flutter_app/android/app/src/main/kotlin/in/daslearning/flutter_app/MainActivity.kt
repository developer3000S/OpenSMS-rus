package `in`.daslearning.flutter_app

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class MainActivity : FlutterActivity() {

    private val smsChannel = "opensms/sms"
    private val smsEventsChannel = "opensms/sms-events"
    private val permRequestCode = 1001

    // Outbound events channel (native -> Dart). Set in configureFlutterEngine.
    private var eventsChannel: MethodChannel? = null

    companion object {
        private const val ACTION_SENT = "in.daslearning.flutter_app.SMS_SENT"
        private const val ACTION_DELIVERED = "in.daslearning.flutter_app.SMS_DELIVERED"

        // trackingId -> "delivered" | "undelivered" | "failed"
        private val deliveryReports = ConcurrentHashMap<String, String>()
        // trackingId -> number of parts still awaiting a sent report
        private val pendingSentParts = ConcurrentHashMap<String, Int>()
        // trackingId -> number of parts still awaiting a delivered report
        private val pendingDeliveredParts = ConcurrentHashMap<String, Int>()
    }

    // Broadcast receivers for sent/delivered PendingIntents. Registered
    // in onCreate (not the manifest) because the intents are explicit
    // and only need to live as long as the activity/engine.
    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val trackingId = intent?.getStringExtra("trackingId") ?: return
            val ok = resultCode == Activity.RESULT_OK
            onPartSent(trackingId, ok)
        }
    }

    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val trackingId = intent?.getStringExtra("trackingId") ?: return
            val ok = resultCode == Activity.RESULT_OK
            onPartDelivered(trackingId, ok)
        }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        registerReceiver(sentReceiver, IntentFilter(ACTION_SENT))
        registerReceiver(deliveredReceiver, IntentFilter(ACTION_DELIVERED))
    }

    override fun onDestroy() {
        unregisterReceiver(sentReceiver)
        unregisterReceiver(deliveredReceiver)
        super.onDestroy()
    }

    /** Pushes a terminal delivery report to Dart (best-effort; polling
     *  remains the fallback when the engine/isolate is unavailable). */
    private fun pushDeliveryReport(trackingId: String, outcome: String) {
        val channel = eventsChannel ?: return
        runOnUiThread {
            channel.invokeMethod(
                "deliveryReport",
                mapOf("trackingId" to trackingId, "outcome" to outcome)
            )
        }
    }

    private fun onPartSent(trackingId: String, ok: Boolean) {
        if (!ok) {
            deliveryReports[trackingId] = "failed"
            pendingSentParts.remove(trackingId)
            pendingDeliveredParts.remove(trackingId)
            pushDeliveryReport(trackingId, "failed")
            return
        }
        val remaining = (pendingSentParts[trackingId] ?: 1) - 1
        if (remaining <= 0) pendingSentParts.remove(trackingId)
        else pendingSentParts[trackingId] = remaining
    }

    private fun onPartDelivered(trackingId: String, ok: Boolean) {
        if (!ok) {
            deliveryReports[trackingId] = "undelivered"
            pendingDeliveredParts.remove(trackingId)
            pushDeliveryReport(trackingId, "undelivered")
            return
        }
        val remaining = (pendingDeliveredParts[trackingId] ?: 1) - 1
        if (remaining <= 0) {
            pendingDeliveredParts.remove(trackingId)
            if (deliveryReports[trackingId] != "failed") {
                deliveryReports[trackingId] = "delivered"
                pushDeliveryReport(trackingId, "delivered")
            }
        } else {
            pendingDeliveredParts[trackingId] = remaining
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        eventsChannel = MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger, smsEventsChannel
        )
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, smsChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "sendSms" -> {
                        val phone = call.argument<String>("phone") ?: ""
                        val message = call.argument<String>("message") ?: ""
                        sendSms(phone, message, result)
                    }
                    "sendSmsTracked" -> {
                        val phone = call.argument<String>("phone") ?: ""
                        val message = call.argument<String>("message") ?: ""
                        val trackingId = call.argument<String>("trackingId") ?: ""
                        sendSmsTracked(phone, message, trackingId, result)
                    }
                    "pollDelivery" -> {
                        val trackingId = call.argument<String>("trackingId") ?: ""
                        result.success(deliveryReports[trackingId])
                    }
                    "readInbox" -> {
                        val limit = call.argument<Int>("limit") ?: 200
                        result.success(readInboxJson(limit))
                    }
                    "channelInfo" -> {
                        result.success(channelInfoMap())
                    }
                    "checkPermissions" -> {
                        val perms = requiredPermissions()
                        val granted = perms.all {
                            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
                        }
                        result.success(granted)
                    }
                    "requestPermissions" -> {
                        val perms = requiredPermissions()
                        ActivityCompat.requestPermissions(this, perms.toTypedArray(), permRequestCode)
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun requiredPermissions(): List<String> {
        val perms = mutableListOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return perms
    }

    private fun smsManager(): SmsManager {
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        return manager ?: SmsManager.getDefault()
    }

    private fun sendSms(phone: String, message: String, result: MethodChannel.Result) {
        try {
            val manager = smsManager()
            val parts = manager.divideMessage(message)
            if (parts.size > 1) {
                manager.sendMultipartTextMessage(phone, null, parts, null, null)
            } else {
                manager.sendTextMessage(phone, null, message, null, null)
            }
            result.success(true)
        } catch (e: Exception) {
            result.success(false)
        }
    }

    private fun pendingIntent(action: String, trackingId: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).apply {
            setPackage(packageName)
            putExtra("trackingId", trackingId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(this, requestCode, intent, flags)
    }

    private fun sendSmsTracked(
        phone: String,
        message: String,
        trackingId: String,
        result: MethodChannel.Result
    ) {
        try {
            val manager = smsManager()
            val parts = manager.divideMessage(message)
            val partCount = maxOf(parts.size, 1)
            val baseCode = trackingId.hashCode()
            deliveryReports.remove(trackingId)
            pendingSentParts[trackingId] = partCount
            pendingDeliveredParts[trackingId] = partCount

            if (parts.size > 1) {
                val sentIntents = ArrayList<PendingIntent>()
                val deliveredIntents = ArrayList<PendingIntent>()
                for (i in parts.indices) {
                    sentIntents.add(pendingIntent(ACTION_SENT, trackingId, baseCode + i * 2))
                    deliveredIntents.add(pendingIntent(ACTION_DELIVERED, trackingId, baseCode + i * 2 + 1))
                }
                manager.sendMultipartTextMessage(phone, null, parts, sentIntents, deliveredIntents)
            } else {
                val sentIntent = pendingIntent(ACTION_SENT, trackingId, baseCode)
                val deliveredIntent = pendingIntent(ACTION_DELIVERED, trackingId, baseCode + 1)
                manager.sendTextMessage(phone, null, message, sentIntent, deliveredIntent)
            }
            result.success(mapOf("accepted" to true, "trackable" to true))
        } catch (e: Exception) {
            deliveryReports.remove(trackingId)
            pendingSentParts.remove(trackingId)
            pendingDeliveredParts.remove(trackingId)
            result.success(
                mapOf(
                    "accepted" to false,
                    "trackable" to false,
                    "error" to (e.message ?: e.toString())
                )
            )
        }
    }

    private fun readInboxJson(limit: Int): String {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return "[]"

        val array = JSONArray()
        try {
            val uri = Telephony.Sms.Inbox.CONTENT_URI
            val projection = arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE
            )
            contentResolver.query(
                uri, projection, null, null,
                "${Telephony.Sms.DATE} DESC LIMIT $limit"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val idIndex = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                    val addressIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                    val bodyIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                    val dateIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                    val id = cursor.getString(idIndex) ?: continue
                    val sender = cursor.getString(addressIndex) ?: ""
                    val body = cursor.getString(bodyIndex) ?: ""
                    val date = cursor.getLong(dateIndex)
                    val item = JSONObject()
                    item.put("id", "sms_$id")
                    item.put("sender", sender)
                    item.put("body", body)
                    item.put(
                        "receivedAt",
                        java.text.SimpleDateFormat(
                            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                            java.util.Locale.US
                        ).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                            .format(java.util.Date(date))
                    )
                    array.put(item)
                }
            }
        } catch (e: Exception) {
            // Provider read failed: serve an empty array; the Dart side
            // keeps whatever it already stored.
            return "[]"
        }
        return array.toString()
    }

    private fun channelInfoMap(): Map<String, Any?> {
        val telephony = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val sendGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED
        val readGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED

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
                subscriptionId = try {
                    telephony.subscriptionId
                } catch (e: Exception) {
                    null
                }
            }
        }

        val ready = sendGranted && telephony != null
        return mapOf(
            "transport" to "android",
            "ready" to ready,
            "detail" to (if (ready) "Android SmsManager" else "Telephony or SEND_SMS permission unavailable"),
            "model" to Build.MODEL,
            "hasTelephony" to (telephony != null),
            "sendSmsGranted" to sendGranted,
            "readSmsGranted" to readGranted,
            "simState" to simState,
            "operator" to operator,
            "phoneType" to phoneType,
            "subscriptionId" to subscriptionId
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The UI re-checks permissions on the next server-start attempt.
    }
}
