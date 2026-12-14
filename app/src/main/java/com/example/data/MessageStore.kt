package com.example.data

import com.example.domain.SmsMessage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

class MessageStore(smsDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    private val lock = Any()
    private val file: File
    private val messages = mutableListOf<SmsMessage>()

    init {
        if (!smsDir.exists()) smsDir.mkdirs()
        file = File(smsDir, "messages.json")
        load()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.readLines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    try {
                        messages.add(json.decodeFromString<SmsMessage>(trimmed))
                    } catch (_: Exception) {
                        // Skip corrupted lines
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore read errors
        }
    }

    private fun persistLocked() {
        val content = buildString {
            for (m in messages) {
                appendLine(json.encodeToString(m))
            }
        }
        file.writeText(content)
    }

    fun all(): List<SmsMessage> = synchronized(lock) {
        messages.map { it.copy(events = it.events.toMutableList()) }
    }

    fun byId(id: String): SmsMessage? = synchronized(lock) {
        messages.firstOrNull { it.id == id }?.let { it.copy(events = it.events.toMutableList()) }
    }

    fun byClientRequestId(clientRequestId: String): SmsMessage? = synchronized(lock) {
        messages.firstOrNull { it.clientRequestId == clientRequestId }
            ?.let { it.copy(events = it.events.toMutableList()) }
    }

    fun add(message: SmsMessage) = synchronized(lock) {
        messages.add(message)
        persistLocked()
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = messages.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun recordEvent(id: String, eventStatus: String, detail: String? = null): SmsMessage? =
        synchronized(lock) {
            val target = messages.firstOrNull { it.id == id } ?: return@synchronized null
            target.record(eventStatus, detail)
            target.touch()
            persistLocked()
            target.copy(events = target.events.toMutableList())
        }

    fun transition(
        id: String,
        newStatus: String,
        error: String? = null,
        detail: String? = null
    ): Pair<Boolean, SmsMessage?> = synchronized(lock) {
        val target = messages.firstOrNull { it.id == id } ?: return@synchronized (false to null)
        val changed = target.transitionTo(newStatus, detail = detail ?: error)
        target.error = error
        if (!changed) {
            target.touch()
        }
        persistLocked()
        changed to target.copy(events = target.events.toMutableList())
    }

    data class Page(val items: List<SmsMessage>, val total: Int)

    fun list(
        status: String? = null,
        number: String? = null,
        from: Instant? = null,
        to: Instant? = null,
        limit: Int = 50,
        offset: Int = 0
    ): Page = synchronized(lock) {
        val filtered = messages.asSequence().filter { m ->
            if (status != null && m.status != status) return@filter false
            if (number != null && m.number != number) return@filter false
            val created = runCatching { Instant.parse(m.createdAt) }.getOrNull()
            if (from != null && created != null && created.isBefore(from)) return@filter false
            if (to != null && created != null && created.isAfter(to)) return@filter false
            true
        }.sortedByDescending { it.createdAt }.toList()

        val total = filtered.size
        val paged = if (offset >= filtered.size) {
            emptyList()
        } else {
            filtered.subList(offset, minOf(filtered.size, offset + limit))
        }.map { it.copy(events = it.events.toMutableList()) }

        Page(items = paged, total = total)
    }
}
