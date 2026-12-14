package com.example.server

import com.example.data.WebhookStore
import com.example.domain.IncomingMessage
import com.example.domain.SmsMessage
import com.example.domain.WebhookSubscription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class WebhookPayload(
    val event: String,
    val timestamp: String,
    val message: SmsMessage? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val inboxMessage: IncomingMessage? = null,
    val detail: String? = null
)

data class WebhookDeliveryResult(
    val ok: Boolean,
    val statusCode: Int? = null,
    val attempts: Int,
    val error: String? = null
)

class WebhookDispatcher(
    private val store: WebhookStore,
    private val log: (String) -> Unit,
    private val allowPrivate: Boolean = false,
    private val resolver: (String) -> Array<InetAddress> = { host -> InetAddress.getAllByName(host) }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    suspend fun validateUrl(url: String): String? = withContext(Dispatchers.IO) {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return@withContext "Invalid URL"
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return@withContext "URL scheme must be http or https"
        }
        val host = uri.host
        if (host.isNullOrBlank()) {
            return@withContext "URL must contain a host"
        }
        if (allowPrivate) return@withContext null

        val isLiteralIp = isIpLiteral(host)
        val addresses = try {
            resolver(host)
        } catch (_: Exception) {
            return@withContext "Could not resolve URL host"
        }
        if (addresses.isEmpty()) {
            return@withContext "Could not resolve URL host"
        }
        for (addr in addresses) {
            if (isBlockedAddress(addr)) {
                return@withContext if (isLiteralIp) {
                    "URL host is a private or reserved address"
                } else {
                    "URL host resolves to a private or reserved address"
                }
            }
        }
        null
    }

    private fun isIpLiteral(host: String): Boolean {
        val clean = host.removePrefix("[").removeSuffix("]")
        val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        return ipv4.matches(clean) || clean.contains(':')
    }

    private fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isAnyLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        if (address is Inet4Address) {
            val raw = address.address
            if (raw.size == 4) {
                val a = raw[0].toInt() and 0xFF
                val b = raw[1].toInt() and 0xFF
                if (a == 10) return true
                if (a == 127) return true
                if (a == 172 && b in 16..31) return true
                if (a == 192 && b == 168) return true
                if (a == 169 && b == 254) return true
                if (a == 0) return true
                if (a == 100 && b in 64..127) return true // CGNAT 100.64.0.0/10
            }
        } else if (address is Inet6Address) {
            val raw = address.address
            if (raw.size == 16) {
                val b0 = raw[0].toInt() and 0xFF
                val b1 = raw[1].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 unique local
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 link local
            }
        }
        return false
    }

    fun notify(message: SmsMessage, detail: String?) {
        val event = "sms.${message.status}"
        val targets = store.forEvent(event)
        if (targets.isEmpty()) return
        val payload = WebhookPayload(
            event = event,
            timestamp = Instant.now().toString(),
            message = message,
            detail = detail
        )
        for (sub in targets) {
            scope.launch {
                val result = deliver(sub, payload)
                if (result.ok) {
                    log("Webhook ${sub.id} delivered (${result.statusCode})")
                } else {
                    log(
                        "Webhook ${sub.id} failed after ${result.attempts} attempts: " +
                            (result.error ?: result.statusCode?.toString() ?: "unknown")
                    )
                }
            }
        }
    }

    fun notifyIncoming(incomingMessage: IncomingMessage) {
        val event = "sms.received"
        val targets = store.forEvent(event)
        if (targets.isEmpty()) return
        val payload = WebhookPayload(
            event = event,
            timestamp = Instant.now().toString(),
            message = null,
            inboxMessage = incomingMessage,
            detail = null
        )
        for (sub in targets) {
            scope.launch {
                val result = deliver(sub, payload)
                if (result.ok) {
                    log("Webhook ${sub.id} delivered (${result.statusCode})")
                } else {
                    log(
                        "Webhook ${sub.id} failed after ${result.attempts} attempts: " +
                            (result.error ?: result.statusCode?.toString() ?: "unknown")
                    )
                }
            }
        }
    }

    suspend fun testSubscription(sub: WebhookSubscription): WebhookDeliveryResult {
        val payload = WebhookPayload(
            event = "sms.test",
            timestamp = Instant.now().toString(),
            message = null,
            detail = "OpenSMS webhook test ping"
        )
        return deliver(sub, payload)
    }

    private suspend fun deliver(
        sub: WebhookSubscription,
        payload: WebhookPayload
    ): WebhookDeliveryResult = withContext(Dispatchers.IO) {
        val body = json.encodeToString(payload)
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        var lastError: String? = null
        var lastStatus: Int? = null

        for (attempt in 1..MAX_ATTEMPTS) {
            val invalid = validateUrl(sub.url)
            if (invalid != null) {
                return@withContext WebhookDeliveryResult(
                    ok = false,
                    attempts = attempt - 1,
                    error = invalid
                )
            }
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(sub.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = REQUEST_TIMEOUT_MS
                    readTimeout = REQUEST_TIMEOUT_MS
                    doOutput = true
                    instanceFollowRedirects = false
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-OpenSMS-Event", payload.event)
                    val secret = sub.secret
                    if (!secret.isNullOrEmpty()) {
                        setRequestProperty("X-OpenSMS-Signature", "sha256=${hmacSha256(secret, bodyBytes)}")
                    }
                }
                conn.outputStream.use { it.write(bodyBytes) }
                val code = conn.responseCode
                lastStatus = code
                runCatching {
                    val stream = if (code >= 400) conn.errorStream else conn.inputStream
                    stream?.use { it.readBytes() }
                }
                if (code in 200..299) {
                    return@withContext WebhookDeliveryResult(
                        ok = true,
                        statusCode = code,
                        attempts = attempt
                    )
                }
                lastError = "HTTP $code"
            } catch (e: Exception) {
                lastError = e.message ?: e.toString()
            } finally {
                conn?.disconnect()
            }
            if (attempt < MAX_ATTEMPTS) {
                delay(200L * attempt)
            }
        }
        WebhookDeliveryResult(
            ok = false,
            statusCode = lastStatus,
            attempts = MAX_ATTEMPTS,
            error = lastError
        )
    }

    private fun hmacSha256(secret: String, data: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        const val REQUEST_TIMEOUT_MS = 5000
    }
}
