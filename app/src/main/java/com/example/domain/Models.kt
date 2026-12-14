package com.example.domain

import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class SmsEvent(
    val status: String,
    val at: String,
    val detail: String? = null
)

@Serializable
data class SmsMessage(
    val id: String,
    val clientRequestId: String? = null,
    val number: String,
    val text: String,
    var status: String,
    val segments: Int,
    val encoding: String,
    val createdAt: String,
    var updatedAt: String,
    val sendAt: String? = null,
    val retryOf: String? = null,
    var error: String? = null,
    val events: MutableList<SmsEvent> = mutableListOf(SmsEvent(status, createdAt))
) {
    fun touch() {
        updatedAt = Instant.now().toString()
    }

    fun transitionTo(newStatus: String, detail: String? = null): Boolean {
        if (status == newStatus) return false
        status = newStatus
        events.add(SmsEvent(status = newStatus, at = Instant.now().toString(), detail = detail))
        touch()
        return true
    }

    fun record(eventStatus: String, detail: String? = null) {
        events.add(SmsEvent(status = eventStatus, at = Instant.now().toString(), detail = detail))
    }

    companion object {
        const val STATUS_SCHEDULED = "scheduled"
        const val STATUS_QUEUED = "queued"
        const val STATUS_SENDING = "sending"
        const val STATUS_DISPATCHED = "dispatched"
        const val STATUS_DELIVERED = "delivered"
        const val STATUS_FAILED = "failed"
        const val STATUS_UNDELIVERED = "undelivered"
        const val STATUS_CANCELLED = "cancelled"

        val ALL_STATUSES = listOf(
            STATUS_SCHEDULED,
            STATUS_QUEUED,
            STATUS_SENDING,
            STATUS_DISPATCHED,
            STATUS_DELIVERED,
            STATUS_FAILED,
            STATUS_UNDELIVERED,
            STATUS_CANCELLED
        )

        val RETRYABLE_STATUSES = setOf(
            STATUS_FAILED,
            STATUS_UNDELIVERED,
            STATUS_CANCELLED
        )
    }
}

@Serializable
data class IncomingMessage(
    val id: String,
    val sender: String,
    val body: String,
    val receivedAt: String
)

private val TEMPLATE_VAR_REGEX = Regex("\\{\\{\\s*([A-Za-z0-9_]+)\\s*\\}\\}")

@Serializable
data class MessageTemplate(
    val id: String,
    val text: String
) {
    fun render(variables: Map<String, String>): String? {
        var missing = false
        val rendered = TEMPLATE_VAR_REGEX.replace(text) { match ->
            val name = match.groupValues[1]
            val value = variables[name]
            if (value == null) {
                missing = true
                match.value
            } else {
                value
            }
        }
        return if (missing) null else rendered
    }
}

@Serializable
data class WebhookSubscription(
    val id: String,
    val url: String,
    val events: List<String> = emptyList(),
    val secret: String? = null,
    val active: Boolean = true,
    val createdAt: String
) {
    fun wants(event: String): Boolean = active && (events.isEmpty() || events.contains(event))
}

enum class DeliveryOutcome(val wireValue: String) {
    DELIVERED("delivered"),
    UNDELIVERED("undelivered"),
    FAILED("failed");

    companion object {
        fun fromWire(raw: String?): DeliveryOutcome? = entries.firstOrNull { it.wireValue == raw }
    }
}

data class SendResult(
    val accepted: Boolean,
    val trackable: Boolean = false,
    val error: String? = null
)

@Serializable
data class ChannelInfo(
    val transport: String,
    val ready: Boolean,
    val detail: String? = null,
    val model: String? = null,
    val hasTelephony: Boolean? = null,
    val sendSmsGranted: Boolean? = null,
    val readSmsGranted: Boolean? = null,
    val simState: String? = null,
    val operator: String? = null,
    val phoneType: String? = null,
    val subscriptionId: Int? = null
)

@Serializable
data class AppConfig(
    val app: String = "opensms",
    val port: Int = DEFAULT_PORT,
    val boot: Boolean = false,
    val permissions: Boolean = false
) {
    companion object {
        const val APP_NAME = "opensms"
        const val DEFAULT_PORT = 9292
    }
}

@Serializable
data class ApiKeyEntry(
    val name: String = AppConfig.APP_NAME,
    val scopes: List<String> = listOf("sms:write")
)

@Serializable
data class HealthStatus(
    val status: String,
    val uptimeSeconds: Long,
    val port: Int,
    val transportReady: Boolean
)
