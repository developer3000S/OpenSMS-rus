package com.example.server

import com.example.data.ConfigStore
import com.example.data.InboxStore
import com.example.data.MessageStore
import com.example.data.TemplateStore
import com.example.data.WebhookStore
import com.example.domain.SmsMessage
import com.example.domain.WebhookSubscription
import com.example.domain.analyzeSmsText
import com.example.domain.cleanAndValidatePhone
import com.example.sms.SmsTransport
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.host
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.SecureRandom
import java.time.Instant

class SmsHttpServer(
    private val configStore: ConfigStore,
    private val log: (String) -> Unit,
    private val transport: SmsTransport,
    private val messageStore: MessageStore? = null,
    private val inboxStore: InboxStore? = null,
    private val templateStore: TemplateStore? = null,
    private val webhookStore: WebhookStore? = null,
    private val allowPrivateWebhooks: Boolean = false
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }
    private val random = SecureRandom()

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var dispatcher: MessageDispatcher? = null
    private var webhookDispatcher: WebhookDispatcher? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    suspend fun start(port: Int, host: String = "0.0.0.0"): Int {
        if (server != null) return port

        if (webhookStore != null) {
            webhookDispatcher = WebhookDispatcher(webhookStore, log, allowPrivate = allowPrivateWebhooks)
        }
        if (messageStore != null) {
            val wh = webhookDispatcher
            dispatcher = MessageDispatcher(
                store = messageStore,
                transport = transport,
                log = log,
                onTransition = if (wh == null) null else { msg, detail -> wh.notify(msg, detail) }
            ).also { it.start() }
        }

        val engine = embeddedServer(CIO, port = port, host = host) {
            routing {
                post("/sms") { handleLegacySms(call) }
                post("/sms/") { handleLegacySms(call) }

                post("/control") { handleControl(call) }
                post("/control/") { handleControl(call) }

                get("/docs") { handleDocs(call) }

                post("/sms/messages/batch") { handleBatchMessages(call) }
                post("/sms/messages") { handleCreateMessage(call) }
                get("/sms/messages") { handleListMessages(call) }
                get("/sms/messages/{id}/events") { handleMessageEvents(call) }
                get("/sms/messages/{id}") { handleGetMessage(call) }
                post("/sms/messages/{id}/cancel") { handleCancelMessage(call) }
                post("/sms/messages/{id}/retry") { handleRetryMessage(call) }

                post("/sms/validate") { handleValidate(call) }
                get("/sms/stats") { handleStats(call) }
                get("/sms/channel") { handleChannel(call) }

                get("/sms/inbox") { handleListInbox(call) }
                get("/sms/inbox/{id}") { handleGetInbox(call) }

                post("/sms/webhooks") { handleCreateWebhook(call) }
                get("/sms/webhooks") { handleListWebhooks(call) }
                post("/sms/webhooks/{id}/test") { handleTestWebhook(call) }
                delete("/sms/webhooks/{id}") { handleDeleteWebhook(call) }

                get("/sms/templates") { handleListTemplates(call) }
                post("/sms/templates") { handleCreateTemplate(call) }
                get("/sms/templates/{id}") { handleGetTemplate(call) }
                put("/sms/templates/{id}") { handleUpdateTemplate(call) }
                delete("/sms/templates/{id}") { handleDeleteTemplate(call) }
            }
        }
        engine.start(wait = false)
        val boundPort = engine.engine.resolvedConnectors().firstOrNull()?.port ?: port
        server = engine
        isRunning = true
        log("Ktor CIO API server started on port $boundPort")
        return boundPort
    }

    fun stop() {
        dispatcher?.stop()
        dispatcher = null
        webhookDispatcher = null
        server?.stop(gracePeriodMillis = 200, timeoutMillis = 1000)
        server = null
        if (isRunning) {
            isRunning = false
            log("Ktor CIO API server stopped")
        }
    }

    private suspend fun authorize(call: ApplicationCall): Boolean {
        val clientIp = call.request.local.remoteAddress
        val auth = call.request.headers["Authorization"] ?: ""
        val token = if (auth.startsWith("Bearer ")) auth.removePrefix("Bearer ").trim() else ""
        if (!configStore.isValidKey(token)) {
            log("Authentication failed from IP: $clientIp")
            respondJson(
                call,
                HttpStatusCode.Unauthorized,
                buildJsonObject { put("detail", "Invalid or expired API key") }
            )
            return false
        }
        log("Authenticated request from: $clientIp")
        return true
    }

    private suspend fun respondJson(
        call: ApplicationCall,
        status: HttpStatusCode,
        element: JsonElement
    ) {
        call.respondText(
            text = json.encodeToString(JsonElement.serializer(), element),
            contentType = ContentType.Application.Json,
            status = status
        )
    }

    private suspend fun readJsonObject(call: ApplicationCall): JsonObject? {
        return try {
            val raw = call.receiveText()
            json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun handleLegacySms(call: ApplicationCall) {
        if (!authorize(call)) return
        val item = readJsonObject(call)
        if (item == null) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val rawNumber = item["number"]?.jsonPrimitive?.contentOrNull
        val validPhone = cleanAndValidatePhone(rawNumber)
        if (validPhone == null) {
            log("Invalid phone number: $rawNumber")
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid phone number") })
            return
        }
        val text = item["text"]?.let { if (it is JsonPrimitive && it.isString) it.content else "" } ?: ""
        val stat = transport.send(validPhone, text)
        if (stat) log("SMS dispatched to: $validPhone") else log("SMS failed to: $validPhone")
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("stat", stat) })
    }

    private suspend fun handleControl(call: ApplicationCall) {
        val body = call.receiveText()
        call.respondText(body, ContentType.Application.Json, HttpStatusCode.OK)
    }

    private suspend fun handleDocs(call: ApplicationCall) {
        val html = """
            <!doctype html><html><head><title>OpenSMS API</title></head><body>
            <h1>OpenSMS API</h1>
            <p>POST /sms/ with {"number":"+1234567890","text":"Hello"} and header <code>Authorization: Bearer &lt;api-key&gt;</code>.</p>
            <p>Async API: POST /sms/messages, GET /sms/messages/{id}, GET /sms/messages/{id}/events,
            POST /sms/messages/batch, POST /sms/messages/{id}/cancel, POST /sms/messages/{id}/retry,
            POST /sms/validate, GET /sms/stats, GET /sms/channel, GET /sms/inbox, /sms/webhooks, /sms/templates.</p>
            </body></html>
        """.trimIndent()
        call.respondText(html, ContentType.Text.Html, HttpStatusCode.OK)
    }

    // ---------------- Async Messages API ----------------

    private fun newMessageId(): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        val suffix = buildString(20) { repeat(20) { append(chars[random.nextInt(chars.length)]) } }
        return "msg_$suffix"
    }

    private fun renderText(item: JsonObject): Pair<String?, String?> {
        val templateIdEl = item["templateId"]
        val templateId = (templateIdEl as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (templateId.isNullOrEmpty()) {
            return null to "Field \"text\" is required"
        }
        val templates = templateStore ?: return null to "Templates API is not enabled"
        val template = templates.byId(templateId) ?: return null to "Template not found"

        val varsMap = mutableMapOf<String, String>()
        val rawVars = item["variables"]
        if (rawVars is JsonObject) {
            for ((k, v) in rawVars) {
                if (v !is JsonNull) {
                    varsMap[k] = if (v is JsonPrimitive) v.content else v.toString()
                }
            }
        }
        val rendered = template.render(varsMap)
        if (rendered.isNullOrEmpty()) {
            return null to "Missing template variable"
        }
        return rendered to null
    }

    private fun enqueue(
        store: MessageStore,
        item: JsonObject,
        retryOf: String? = null
    ): Pair<SmsMessage?, String?> {
        val rawNumber = (item["number"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val validPhone = cleanAndValidatePhone(rawNumber)
            ?: return null to "Invalid phone number"

        val directText = (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val text = if (!directText.isNullOrEmpty()) {
            directText
        } else {
            val (rendered, err) = renderText(item)
            if (rendered == null) return null to err
            rendered
        }

        val clientRequestId = (item["clientRequestId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (!clientRequestId.isNullOrEmpty()) {
            val existing = store.byClientRequestId(clientRequestId)
            if (existing != null) return existing to null
        }

        var sendAtInstant: Instant? = null
        val rawSendAt = item["sendAt"]
        if (rawSendAt != null && rawSendAt !is JsonNull) {
            if (rawSendAt !is JsonPrimitive || !rawSendAt.isString) {
                return null to "Field \"sendAt\" must be an ISO8601 string"
            }
            sendAtInstant = runCatching { Instant.parse(rawSendAt.content) }.getOrNull()
                ?: return null to "Invalid \"sendAt\" timestamp"
        }

        val now = Instant.now()
        val scheduled = sendAtInstant != null && sendAtInstant.isAfter(now)
        val info = analyzeSmsText(text)
        val nowStr = now.toString()

        val message = SmsMessage(
            id = newMessageId(),
            clientRequestId = clientRequestId,
            number = validPhone,
            text = text,
            status = if (scheduled) SmsMessage.STATUS_SCHEDULED else SmsMessage.STATUS_QUEUED,
            segments = info.segments,
            encoding = info.encoding,
            createdAt = nowStr,
            updatedAt = nowStr,
            sendAt = sendAtInstant?.toString(),
            retryOf = retryOf
        )
        store.add(message)
        dispatcher?.kick()
        return message to null
    }

    private suspend fun handleCreateMessage(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val (created, error) = enqueue(store, item)
        if (created == null) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", error ?: "Bad request") })
            return
        }
        respondJson(call, HttpStatusCode.Accepted, json.encodeToJsonElement(created))
    }

    private suspend fun handleBatchMessages(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val body = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val rawList = body["messages"] as? JsonArray
        if (rawList == null || rawList.isEmpty()) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"messages\" must be a non-empty array") })
            return
        }
        val results = buildJsonArray {
            for (entry in rawList) {
                if (entry !is JsonObject) {
                    add(buildJsonObject {
                        put("status", "rejected")
                        put("error", "Message must be an object")
                    })
                    continue
                }
                val (created, error) = enqueue(store, entry)
                if (created == null) {
                    val reqId = (entry["clientRequestId"] as? JsonPrimitive)?.contentOrNull
                    add(buildJsonObject {
                        if (reqId != null) put("clientRequestId", reqId) else put("clientRequestId", JsonNull)
                        put("status", "rejected")
                        put("error", error ?: "Invalid message")
                    })
                } else {
                    add(buildJsonObject {
                        if (created.clientRequestId != null) put("clientRequestId", created.clientRequestId) else put("clientRequestId", JsonNull)
                        put("id", created.id)
                        put("status", created.status)
                        put("error", JsonNull)
                    })
                }
            }
        }
        respondJson(call, HttpStatusCode.Accepted, buildJsonObject { put("results", results) })
    }

    private suspend fun handleListMessages(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val q = call.request.queryParameters
        val status = q["status"]
        val number = q["number"]?.let { cleanAndValidatePhone(it) }
        val from = q["from"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val to = q["to"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val limit = (q["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 500)
        val offset = (q["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

        val page = store.list(status, number, from, to, limit, offset)
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("items", json.encodeToJsonElement(page.items))
            put("total", page.total)
            put("limit", limit)
            put("offset", offset)
        })
    }

    private suspend fun handleGetMessage(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val message = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Message not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(message))
    }

    private suspend fun handleMessageEvents(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val message = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Message not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("id", message.id)
            put("status", message.status)
            put("events", json.encodeToJsonElement(message.events))
        })
    }

    private suspend fun handleCancelMessage(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val message = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Message not found") })
            return
        }
        if (message.status != SmsMessage.STATUS_SCHEDULED) {
            respondJson(call, HttpStatusCode.Conflict, buildJsonObject {
                put("detail", "Only scheduled messages can be cancelled")
                put("status", message.status)
            })
            return
        }
        val (changed, updated) = store.transition(id, SmsMessage.STATUS_CANCELLED)
        if (updated != null) {
            if (changed) dispatcher?.notifyMessageTransition(updated)
            respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(updated))
        }
    }

    private suspend fun handleRetryMessage(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Messages API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val original = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Message not found") })
            return
        }
        if (original.status !in SmsMessage.RETRYABLE_STATUSES) {
            respondJson(call, HttpStatusCode.Conflict, buildJsonObject {
                put("detail", "Only failed, undelivered or cancelled messages can be retried")
                put("status", original.status)
            })
            return
        }
        val payload = buildJsonObject {
            put("number", original.number)
            put("text", original.text)
        }
        val (created, error) = enqueue(store, payload, retryOf = original.id)
        if (created == null) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", error ?: "Retry failed") })
            return
        }
        respondJson(call, HttpStatusCode.Accepted, json.encodeToJsonElement(created))
    }

    private suspend fun handleValidate(call: ApplicationCall) {
        if (!authorize(call)) return
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val errors = mutableListOf<String>()
        val rawNumber = (item["number"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val validPhone = cleanAndValidatePhone(rawNumber)
        if (validPhone == null) errors.add("Invalid phone number")

        val directText = (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val text = if (!directText.isNullOrEmpty()) {
            directText
        } else {
            val (rendered, err) = renderText(item)
            if (rendered == null) {
                errors.add(err ?: "Field \"text\" is required")
                null
            } else {
                rendered
            }
        }
        val info = if (!text.isNullOrEmpty()) analyzeSmsText(text) else null
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("valid", errors.isEmpty())
            if (validPhone != null) put("number", validPhone) else put("number", JsonNull)
            put("errors", json.encodeToJsonElement(errors))
            put("characters", info?.characters ?: 0)
            put("encoding", info?.encoding ?: "GSM-7")
            put("segments", info?.segments ?: 0)
        })
    }

    private suspend fun handleStats(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = messageStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Stats API is not enabled") })
            return
        }
        val q = call.request.queryParameters
        val from = q["from"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val to = q["to"]?.let { runCatching { Instant.parse(it) }.getOrNull() }

        val counts = SmsMessage.ALL_STATUSES.associateWith { 0 }.toMutableMap()
        var total = 0
        var segments = 0
        for (m in store.all()) {
            val created = runCatching { Instant.parse(m.createdAt) }.getOrNull()
            if (from != null && created != null && created.isBefore(from)) continue
            if (to != null && created != null && created.isAfter(to)) continue
            total++
            segments += m.segments
            counts[m.status] = (counts[m.status] ?: 0) + 1
        }
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            if (from != null) put("from", from.toString()) else put("from", JsonNull)
            if (to != null) put("to", to.toString()) else put("to", JsonNull)
            put("total", total)
            put("scheduled", counts[SmsMessage.STATUS_SCHEDULED] ?: 0)
            put("queued", counts[SmsMessage.STATUS_QUEUED] ?: 0)
            put("dispatched", counts[SmsMessage.STATUS_DISPATCHED] ?: 0)
            put("delivered", counts[SmsMessage.STATUS_DELIVERED] ?: 0)
            put("failed", counts[SmsMessage.STATUS_FAILED] ?: 0)
            put("undelivered", counts[SmsMessage.STATUS_UNDELIVERED] ?: 0)
            put("cancelled", counts[SmsMessage.STATUS_CANCELLED] ?: 0)
            put("segments", segments)
        })
    }

    private suspend fun handleChannel(call: ApplicationCall) {
        if (!authorize(call)) return
        val info = transport.channelInfo()
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(info))
    }

    // ---------------- Inbox API ----------------

    private suspend fun syncInboxIfPossible(store: InboxStore) {
        try {
            val fresh = transport.readInbox(limit = 200)
            store.mergeFromProvider(fresh)
        } catch (e: Exception) {
            log("Inbox sync failed: ${e.message ?: e}")
        }
    }

    private suspend fun handleListInbox(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = inboxStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Inbox API is not enabled") })
            return
        }
        syncInboxIfPossible(store)
        val q = call.request.queryParameters
        val senderRaw = q["sender"]
        val sender = senderRaw?.let { cleanAndValidatePhone(it) ?: it }
        val from = q["from"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val to = q["to"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val limit = (q["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 500)
        val offset = (q["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

        val page = store.list(sender, from, to, limit, offset)
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("items", json.encodeToJsonElement(page.items))
            put("total", page.total)
            put("limit", limit)
            put("offset", offset)
        })
    }

    private suspend fun handleGetInbox(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = inboxStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Inbox API is not enabled") })
            return
        }
        syncInboxIfPossible(store)
        val id = call.parameters["id"] ?: ""
        val item = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Inbox message not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(item))
    }

    // ---------------- Webhooks API ----------------

    private fun newWebhookId(): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        val suffix = buildString(16) { repeat(16) { append(chars[random.nextInt(chars.length)]) } }
        return "whk_$suffix"
    }

    private suspend fun handleCreateWebhook(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = webhookStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Webhooks API is not enabled") })
            return
        }
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val url = (item["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (url.isNullOrEmpty()) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"url\" is required") })
            return
        }
        val events = mutableListOf<String>()
        val eventsRaw = item["events"]
        if (eventsRaw != null && eventsRaw !is JsonNull) {
            if (eventsRaw !is JsonArray) {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"events\" must be an array") })
                return
            }
            for (e in eventsRaw) {
                val ev = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (ev == null || ev !in WEBHOOK_EVENTS) {
                    respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Unknown webhook event: $ev") })
                    return
                }
                events.add(ev)
            }
        }
        val secretEl = item["secret"]
        val secret = when (secretEl) {
            null, is JsonNull -> null
            is JsonPrimitive -> if (secretEl.isString) secretEl.content else {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"secret\" must be a string") })
                return
            }
            else -> {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"secret\" must be a string") })
                return
            }
        }
        val activeEl = item["active"]
        val active = when (activeEl) {
            null, is JsonNull -> true
            is JsonPrimitive -> activeEl.booleanOrNull ?: run {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"active\" must be a boolean") })
                return
            }
            else -> {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"active\" must be a boolean") })
                return
            }
        }

        val wh = webhookDispatcher ?: WebhookDispatcher(store, log, allowPrivate = allowPrivateWebhooks)
        val invalid = wh.validateUrl(url)
        if (invalid != null) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", invalid) })
            return
        }

        val subscription = WebhookSubscription(
            id = newWebhookId(),
            url = url,
            events = events,
            secret = secret,
            active = active,
            createdAt = Instant.now().toString()
        )
        store.add(subscription)
        log("Webhook subscription created: ${subscription.id} -> $url")
        respondJson(call, HttpStatusCode.Created, json.encodeToJsonElement(subscription))
    }

    private suspend fun handleListWebhooks(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = webhookStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Webhooks API is not enabled") })
            return
        }
        val items = store.all()
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("items", json.encodeToJsonElement(items))
            put("total", items.size)
        })
    }

    private suspend fun handleDeleteWebhook(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = webhookStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Webhooks API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        if (!store.delete(id)) {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Webhook not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("deleted", id) })
    }

    private suspend fun handleTestWebhook(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = webhookStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Webhooks API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val sub = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Webhook not found") })
            return
        }
        val wh = webhookDispatcher ?: WebhookDispatcher(store, log, allowPrivate = allowPrivateWebhooks)
        val result = wh.testSubscription(sub)
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("id", id)
            put("ok", result.ok)
            if (result.statusCode != null) put("status", result.statusCode) else put("status", JsonNull)
            put("attempts", result.attempts)
            if (result.error != null) put("error", result.error) else put("error", JsonNull)
        })
    }

    // ---------------- Templates API ----------------

    private suspend fun handleListTemplates(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = templateStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Templates API is not enabled") })
            return
        }
        val items = store.all()
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("items", json.encodeToJsonElement(items))
            put("total", items.size)
        })
    }

    private suspend fun handleCreateTemplate(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = templateStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Templates API is not enabled") })
            return
        }
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val text = (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (text.isNullOrEmpty()) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"text\" is required") })
            return
        }
        val created = store.add(text)
        respondJson(call, HttpStatusCode.Created, json.encodeToJsonElement(created))
    }

    private suspend fun handleGetTemplate(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = templateStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Templates API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val tpl = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Template not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(tpl))
    }

    private suspend fun handleUpdateTemplate(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = templateStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Templates API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val text = (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (text.isNullOrEmpty()) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"text\" is required") })
            return
        }
        val updated = store.update(id, text) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Template not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(updated))
    }

    private suspend fun handleDeleteTemplate(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = templateStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Templates API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        if (!store.delete(id)) {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Template not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("deleted", id) })
    }

    companion object {
        val WEBHOOK_EVENTS = setOf(
            "sms.scheduled",
            "sms.queued",
            "sms.sending",
            "sms.dispatched",
            "sms.delivered",
            "sms.undelivered",
            "sms.failed",
            "sms.cancelled"
        )
    }
}
