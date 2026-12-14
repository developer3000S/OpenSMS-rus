package com.example.server

import com.example.data.MessageStore
import com.example.domain.DeliveryOutcome
import com.example.domain.SendResult
import com.example.domain.SmsMessage
import com.example.sms.SmsTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

class MessageDispatcher(
    private val store: MessageStore,
    private val transport: SmsTransport,
    private val log: (String) -> Unit,
    private val onTransition: ((SmsMessage, String?) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tickMutex = Mutex()
    private val kickChannel = Channel<Unit>(Channel.CONFLATED)
    private val pendingDelivery = ConcurrentHashMap<String, Instant>()

    private var loopJob: Job? = null
    private var reportsJob: Job? = null

    fun start() {
        if (loopJob != null) return

        // Recover messages left in `sending` across process restarts
        for (m in store.all()) {
            if (m.status == SmsMessage.STATUS_SENDING) {
                transition(m.id, SmsMessage.STATUS_FAILED, error = "Send interrupted by app restart")
                log("Recovered interrupted message ${m.id} -> failed")
            }
        }

        reportsJob = scope.launch {
            transport.deliveryReports.collect { (trackingId, outcome) ->
                applyDeliveryReport(trackingId, outcome)
            }
        }

        loopJob = scope.launch {
            launch {
                while (isActive) {
                    delay(1000)
                    kickChannel.trySend(Unit)
                }
            }
            kickChannel.trySend(Unit)
            for (signal in kickChannel) {
                if (!isActive) break
                tick()
            }
        }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        reportsJob?.cancel()
        reportsJob = null
    }

    fun kick() {
        kickChannel.trySend(Unit)
    }

    fun notifyMessageTransition(message: SmsMessage) {
        onTransition?.invoke(message, message.error)
    }

    private fun transition(
        id: String,
        newStatus: String,
        error: String? = null,
        detail: String? = null
    ): SmsMessage? {
        val (changed, updated) = store.transition(id, newStatus, error = error, detail = detail)
        if (updated != null && changed) {
            onTransition?.invoke(updated, updated.error)
        }
        return updated
    }

    private suspend fun tick() {
        tickMutex.withLock {
            try {
                promoteDue()
                pollDeliveries()
                processNext()
            } catch (e: Exception) {
                log("Dispatcher error: ${e.message ?: e}")
            }
        }
    }

    private fun promoteDue() {
        val now = Instant.now()
        for (m in store.all()) {
            if (m.status == SmsMessage.STATUS_SCHEDULED && m.sendAt != null) {
                val dueAt = runCatching { Instant.parse(m.sendAt) }.getOrNull()
                if (dueAt != null && !dueAt.isAfter(now)) {
                    transition(m.id, SmsMessage.STATUS_QUEUED)
                }
            }
        }
    }

    private suspend fun processNext() {
        val next = store.all().firstOrNull { it.status == SmsMessage.STATUS_QUEUED } ?: return
        transition(next.id, SmsMessage.STATUS_SENDING)

        val result: SendResult = try {
            transport.sendTracked(next.number, next.text, next.id)
        } catch (e: Exception) {
            SendResult(accepted = false, trackable = false, error = e.message ?: e.toString())
        }

        if (result.accepted) {
            transition(next.id, SmsMessage.STATUS_DISPATCHED)
            log("SMS dispatched to: ${next.number}")
            if (result.trackable) {
                pendingDelivery[next.id] = Instant.now()
            }
        } else {
            transition(
                next.id,
                SmsMessage.STATUS_FAILED,
                error = result.error ?: "SMS failed to send"
            )
            log("SMS failed to: ${next.number}")
        }
    }

    private suspend fun pollDeliveries() {
        if (pendingDelivery.isEmpty()) return
        val now = Instant.now()
        for ((id, sentAt) in pendingDelivery.entries.toList()) {
            val message = store.byId(id)
            if (message == null || message.status != SmsMessage.STATUS_DISPATCHED) {
                pendingDelivery.remove(id)
                continue
            }
            if (Duration.between(sentAt, now) > DELIVERY_TIMEOUT) {
                val updated = store.recordEvent(
                    id,
                    "delivery_timeout",
                    detail = "No delivery report within ${DELIVERY_TIMEOUT.toMinutes()} minutes"
                )
                if (updated != null) {
                    onTransition?.invoke(updated, updated.error)
                }
                pendingDelivery.remove(id)
                log("Delivery report timed out for $id")
                continue
            }
            val outcome = runCatching { transport.pollDelivery(id) }.getOrNull()
            if (outcome != null) {
                applyDeliveryReport(id, outcome)
            }
        }
    }

    fun applyDeliveryReport(trackingId: String, outcome: DeliveryOutcome, detail: String? = null): Boolean {
        val message = store.byId(trackingId) ?: return false
        if (message.status != SmsMessage.STATUS_DISPATCHED) return false

        val newStatus = when (outcome) {
            DeliveryOutcome.DELIVERED -> SmsMessage.STATUS_DELIVERED
            DeliveryOutcome.UNDELIVERED -> SmsMessage.STATUS_UNDELIVERED
            DeliveryOutcome.FAILED -> SmsMessage.STATUS_FAILED
        }
        val errorText = when (outcome) {
            DeliveryOutcome.DELIVERED -> null
            DeliveryOutcome.FAILED -> detail ?: "Delivery failed"
            DeliveryOutcome.UNDELIVERED -> detail ?: "Message not delivered"
        }
        transition(trackingId, newStatus, error = errorText, detail = detail)
        pendingDelivery.remove(trackingId)
        log("Delivery report for $trackingId: $newStatus")
        return true
    }

    companion object {
        val DELIVERY_TIMEOUT: Duration = Duration.ofMinutes(10)
    }
}
