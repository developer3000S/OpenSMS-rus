package com.example.sms

import com.example.domain.ChannelInfo
import com.example.domain.DeliveryOutcome
import com.example.domain.IncomingMessage
import com.example.domain.SendResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

interface SmsTransport {
    val deliveryReports: Flow<Pair<String, DeliveryOutcome>> get() = emptyFlow()
    val incomingMessages: Flow<IncomingMessage> get() = emptyFlow()

    suspend fun send(phone: String, message: String): Boolean

    suspend fun sendTracked(phone: String, message: String, trackingId: String): SendResult {
        val ok = send(phone, message)
        return SendResult(accepted = ok, trackable = false)
    }

    suspend fun pollDelivery(trackingId: String): DeliveryOutcome? = null

    suspend fun channelInfo(): ChannelInfo

    suspend fun readInbox(limit: Int = 200): List<IncomingMessage> = emptyList()
}
