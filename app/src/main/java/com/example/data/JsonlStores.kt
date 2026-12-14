package com.example.data

import com.example.domain.IncomingMessage
import com.example.domain.MessageTemplate
import com.example.domain.WebhookSubscription
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import java.time.Instant

class InboxStore(smsDir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val file: File
    private val messages = mutableListOf<IncomingMessage>()

    init {
        if (!smsDir.exists()) smsDir.mkdirs()
        file = File(smsDir, "inbox.json")
        load()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.readLines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    runCatching { json.decodeFromString<IncomingMessage>(trimmed) }
                        .getOrNull()?.let { messages.add(it) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun persistLocked() {
        file.writeText(buildString {
            for (m in messages) appendLine(json.encodeToString(m))
        })
    }

    fun all(): List<IncomingMessage> = synchronized(lock) { messages.toList() }

    fun byId(id: String): IncomingMessage? = synchronized(lock) {
        messages.firstOrNull { it.id == id }
    }

    fun mergeFromProvider(fresh: List<IncomingMessage>): Int = synchronized(lock) {
        if (fresh.isEmpty()) return@synchronized 0
        fun key(m: IncomingMessage): String {
            val ms = runCatching { Instant.parse(m.receivedAt).toEpochMilli() }.getOrDefault(0L)
            return "${m.sender}|$ms|${m.body}"
        }
        val known = messages.mapTo(HashSet()) { key(it) }
        val additions = fresh.filter { !known.contains(key(it)) }
        if (additions.isEmpty()) return@synchronized 0
        messages.addAll(additions)
        messages.sortBy { it.receivedAt }
        persistLocked()
        additions.size
    }

    fun addIfNew(message: IncomingMessage): Boolean = mergeFromProvider(listOf(message)) > 0

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = messages.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    data class Page(val items: List<IncomingMessage>, val total: Int)

    fun list(
        sender: String? = null,
        from: Instant? = null,
        to: Instant? = null,
        limit: Int = 50,
        offset: Int = 0
    ): Page = synchronized(lock) {
        val filtered = messages.asSequence().filter { m ->
            if (sender != null && m.sender != sender) return@filter false
            val received = runCatching { Instant.parse(m.receivedAt) }.getOrNull()
            if (from != null && received != null && received.isBefore(from)) return@filter false
            if (to != null && received != null && received.isAfter(to)) return@filter false
            true
        }.sortedByDescending { it.receivedAt }.toList()

        val total = filtered.size
        val paged = if (offset >= filtered.size) {
            emptyList()
        } else {
            filtered.subList(offset, minOf(filtered.size, offset + limit))
        }
        Page(items = paged, total = total)
    }
}

class TemplateStore(smsDir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val random = SecureRandom()
    private val file: File
    private val templates = mutableListOf<MessageTemplate>()

    init {
        if (!smsDir.exists()) smsDir.mkdirs()
        file = File(smsDir, "templates.json")
        load()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.readLines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    runCatching { json.decodeFromString<MessageTemplate>(trimmed) }
                        .getOrNull()?.let { templates.add(it) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun persistLocked() {
        file.writeText(buildString {
            for (t in templates) appendLine(json.encodeToString(t))
        })
    }

    private fun newId(): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        val suffix = buildString(12) {
            repeat(12) { append(chars[random.nextInt(chars.length)]) }
        }
        return "tpl_$suffix"
    }

    fun all(): List<MessageTemplate> = synchronized(lock) { templates.toList() }

    fun byId(id: String): MessageTemplate? = synchronized(lock) {
        templates.firstOrNull { it.id == id }
    }

    fun add(text: String): MessageTemplate = synchronized(lock) {
        val template = MessageTemplate(id = newId(), text = text)
        templates.add(template)
        persistLocked()
        template
    }

    fun update(id: String, text: String): MessageTemplate? = synchronized(lock) {
        val idx = templates.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized null
        val updated = MessageTemplate(id = id, text = text)
        templates[idx] = updated
        persistLocked()
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = templates.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }
}

class WebhookStore(smsDir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }
    private val lock = Any()
    private val file: File
    private val subscriptions = mutableListOf<WebhookSubscription>()

    init {
        if (!smsDir.exists()) smsDir.mkdirs()
        file = File(smsDir, "webhooks.json")
        load()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.readLines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    runCatching { json.decodeFromString<WebhookSubscription>(trimmed) }
                        .getOrNull()?.let { subscriptions.add(it) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun persistLocked() {
        file.writeText(buildString {
            for (s in subscriptions) appendLine(json.encodeToString(s))
        })
    }

    fun all(): List<WebhookSubscription> = synchronized(lock) { subscriptions.toList() }

    fun byId(id: String): WebhookSubscription? = synchronized(lock) {
        subscriptions.firstOrNull { it.id == id }
    }

    fun add(subscription: WebhookSubscription) = synchronized(lock) {
        subscriptions.add(subscription)
        persistLocked()
    }

    fun update(subscription: WebhookSubscription): WebhookSubscription? = synchronized(lock) {
        val idx = subscriptions.indexOfFirst { it.id == subscription.id }
        if (idx < 0) return@synchronized null
        subscriptions[idx] = subscription
        persistLocked()
        subscription
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = subscriptions.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun forEvent(event: String): List<WebhookSubscription> = synchronized(lock) {
        subscriptions.filter { it.wants(event) }
    }
}
