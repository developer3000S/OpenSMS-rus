package com.example.server

import com.example.data.ConfigStore
import com.example.data.InboxStore
import com.example.data.MessageStore
import com.example.data.TemplateStore
import com.example.data.WebhookStore
import com.example.domain.HealthStatus
import com.example.domain.SmsMessage
import com.example.domain.WebhookSubscription
import com.example.domain.analyzeSmsText
import com.example.domain.cleanAndValidatePhone
import com.example.sms.SmsTransport
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receive
import io.ktor.server.response.respondText
import io.ktor.server.routing.IgnoreTrailingSlash
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

class SmsHttpServer(
    private val configStore: ConfigStore,
    private val log: (String) -> Unit,
    private val transport: SmsTransport,
    private val messageStore: MessageStore? = null,
    private val inboxStore: InboxStore? = null,
    private val templateStore: TemplateStore? = null,
    private val webhookStore: WebhookStore? = null,
    private val logReader: (() -> List<String>)? = null,
    private val allowPrivateWebhooks: Boolean = false
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }
    private val random = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var dispatcher: MessageDispatcher? = null
    private var webhookDispatcher: WebhookDispatcher? = null
    private var incomingJob: Job? = null
    private var startedAt: Instant? = null
    private var boundPort: Int = 0

    @Volatile
    var isRunning: Boolean = false
        private set

    suspend fun start(port: Int, host: String = "0.0.0.0"): Int {
        if (server != null) return boundPort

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

        incomingJob = scope.launch {
            transport.incomingMessages.collect { incoming ->
                val added = inboxStore?.addIfNew(incoming) ?: true
                if (added) {
                    log("Incoming SMS from: ${incoming.sender}")
                    webhookDispatcher?.notifyIncoming(incoming)
                }
            }
        }

        val engine = embeddedServer(CIO, port = port, host = host) {
            install(IgnoreTrailingSlash)
            routing {
                post("/sms") { handleLegacySms(call) }
                post("/control") { handleControl(call) }
                get("/health") { handleHealth(call) }
                get("/docs") { handleDocs(call) }
                get("/openapi.json") { handleOpenApi(call) }

                post("/sms/messages/batch") { handleBatchMessages(call) }
                post("/sms/messages") { handleCreateMessage(call) }
                get("/sms/messages") { handleListMessages(call) }
                get("/sms/messages/{id}/events") { handleMessageEvents(call) }
                get("/sms/messages/{id}") { handleGetMessage(call) }
                delete("/sms/messages/{id}") { handleDeleteMessage(call) }
                post("/sms/messages/{id}/cancel") { handleCancelMessage(call) }
                post("/sms/messages/{id}/retry") { handleRetryMessage(call) }

                post("/sms/validate") { handleValidate(call) }
                get("/sms/stats") { handleStats(call) }
                get("/sms/channel") { handleChannel(call) }
                get("/sms/logs") { handleLogs(call) }

                post("/sms/inbox/sync") { handleSyncInbox(call) }
                get("/sms/inbox") { handleListInbox(call) }
                get("/sms/inbox/{id}") { handleGetInbox(call) }
                delete("/sms/inbox/{id}") { handleDeleteInbox(call) }

                post("/sms/webhooks") { handleCreateWebhook(call) }
                get("/sms/webhooks") { handleListWebhooks(call) }
                get("/sms/webhooks/{id}") { handleGetWebhook(call) }
                put("/sms/webhooks/{id}") { handleUpdateWebhook(call) }
                patch("/sms/webhooks/{id}") { handleUpdateWebhook(call) }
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
        boundPort = engine.engine.resolvedConnectors().firstOrNull()?.port ?: port
        startedAt = Instant.now()
        server = engine
        isRunning = true
        log("Ktor CIO API server started on port $boundPort")
        return boundPort
    }

    fun stop() {
        incomingJob?.cancel()
        incomingJob = null
        dispatcher?.stop()
        dispatcher = null
        webhookDispatcher = null
        server?.stop(gracePeriodMillis = 200, timeoutMillis = 1000)
        server = null
        startedAt = null
        boundPort = 0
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

    private suspend fun readUtf8Body(call: ApplicationCall): String =
        call.receive<ByteArray>().toString(Charsets.UTF_8)

    private suspend fun readJsonObject(call: ApplicationCall): JsonObject? {
        return try {
            val raw = readUtf8Body(call)
            json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun handleHealth(call: ApplicationCall) {
        val uptime = startedAt?.let { Duration.between(it, Instant.now()).seconds.coerceAtLeast(0) } ?: 0L
        val info = transport.channelInfo()
        val payload = HealthStatus(
            status = "ok",
            uptimeSeconds = uptime,
            port = boundPort,
            transportReady = info.ready
        )
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(payload))
    }

    private suspend fun handleLegacySms(call: ApplicationCall) {
        if (!authorize(call)) return
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }
        val rawNumber = (item["number"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val validPhone = cleanAndValidatePhone(rawNumber)
        if (validPhone == null) {
            log("Invalid phone number: $rawNumber")
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid phone number") })
            return
        }
        val text = (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
        val stat = transport.send(validPhone, text)
        if (stat) log("SMS dispatched to: $validPhone") else log("SMS failed to: $validPhone")
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("stat", stat) })
    }

    private suspend fun handleControl(call: ApplicationCall) {
        val body = readUtf8Body(call)
        call.respondText(body, ContentType.Application.Json, HttpStatusCode.OK)
    }

    private suspend fun handleDocs(call: ApplicationCall) {
        val html = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>OpenSMS API Documentation</title>
              <style>
                body{font-family:system-ui,-apple-system,sans-serif;max-width:920px;margin:2rem auto;padding:0 1rem;color:#111827;line-height:1.5}
                h1,h2{color:#17345C}
                code{background:#f3f4f6;padding:2px 6px;border-radius:4px;font-size:.9em}
                pre{background:#111827;color:#f9fafb;padding:1rem;border-radius:8px;overflow:auto}
                table{width:100%;border-collapse:collapse;margin:1rem 0}
                th,td{border:1px solid #e5e7eb;padding:.55rem .75rem;text-align:left;vertical-align:top}
                th{background:#f8fafc}
                .badge{display:inline-block;padding:2px 6px;border-radius:4px;font-size:.75rem;font-weight:700;background:#0B4537;color:#fff}
              </style>
            </head>
            <body>
              <h1>OpenSMS Local HTTP API</h1>
              <p>Authenticate <code>/sms/*</code> requests with <code>Authorization: Bearer &lt;api-key&gt;</code>. OpenAPI spec: <a href="/openapi.json"><code>/openapi.json</code></a>.</p>
              <h2>System &amp; Legacy</h2>
              <table>
                <tr><th>Method</th><th>Path</th><th>Auth</th><th>Description</th></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/health</code></td><td>No</td><td>Server uptime, port, and telephony readiness</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/docs</code></td><td>No</td><td>HTML API documentation</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/openapi.json</code></td><td>No</td><td>OpenAPI 3.0.3 JSON specification</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/control/</code></td><td>No</td><td>Echo passthrough</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/</code></td><td>Bearer</td><td>Legacy synchronous send &rarr; <code>{"stat":true}</code></td></tr>
              </table>
              <h2>Async Messages &amp; Diagnostics</h2>
              <table>
                <tr><th>Method</th><th>Path</th><th>Description</th></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/messages</code></td><td>Queue or schedule SMS (<code>202</code>), supports <code>clientRequestId</code>, <code>sendAt</code>, <code>templateId</code>+<code>variables</code></td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/messages/batch</code></td><td>Batch create up to 500 messages with partial success (<code>202</code>)</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/messages</code></td><td>Filter by <code>status</code>, <code>number</code>, <code>from</code>, <code>to</code>, <code>limit</code>, <code>offset</code></td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/messages/{id}</code></td><td>Get single message status &amp; events</td></tr>
                <tr><td><span class="badge">DELETE</span></td><td><code>/sms/messages/{id}</code></td><td>Delete non-active message record (<code>409</code> if queued/sending)</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/messages/{id}/events</code></td><td>Get status transition history</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/messages/{id}/cancel</code></td><td>Cancel scheduled message</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/messages/{id}/retry</code></td><td>Retry failed/undelivered/cancelled message</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/validate</code></td><td>Validate number, text/template, encoding &amp; segments without sending</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/stats</code></td><td>Aggregated counts per status &amp; total segments</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/channel</code></td><td>Telephony, SIM, operator &amp; permission readiness</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/logs</code></td><td>Recent server and dispatcher logs (<code>limit</code>, <code>offset</code>)</td></tr>
              </table>
              <h2>Inbox, Webhooks &amp; Templates</h2>
              <table>
                <tr><th>Method</th><th>Path</th><th>Description</th></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/inbox</code></td><td>Sync &amp; list incoming SMS (<code>sender</code>, <code>from</code>, <code>to</code>, <code>limit</code>, <code>offset</code>)</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/inbox/sync</code></td><td>Trigger immediate Android SMS inbox sync</td></tr>
                <tr><td><span class="badge">GET</span></td><td><code>/sms/inbox/{id}</code></td><td>Get single incoming SMS</td></tr>
                <tr><td><span class="badge">DELETE</span></td><td><code>/sms/inbox/{id}</code></td><td>Delete stored incoming SMS record</td></tr>
                <tr><td><span class="badge">POST / GET</span></td><td><code>/sms/webhooks</code></td><td>Create or list webhook subscriptions (SSRF-protected)</td></tr>
                <tr><td><span class="badge">GET / PUT / PATCH / DELETE</span></td><td><code>/sms/webhooks/{id}</code></td><td>Inspect, update, or remove a webhook subscription</td></tr>
                <tr><td><span class="badge">POST</span></td><td><code>/sms/webhooks/{id}/test</code></td><td>Send test ping (<code>sms.test</code>)</td></tr>
                <tr><td><span class="badge">GET / POST</span></td><td><code>/sms/templates</code></td><td>List or create <code>{{variable}}</code> templates</td></tr>
                <tr><td><span class="badge">GET / PUT / DELETE</span></td><td><code>/sms/templates/{id}</code></td><td>Read, update, or delete template</td></tr>
              </table>
              <p>Webhook events: <code>sms.scheduled</code>, <code>sms.queued</code>, <code>sms.sending</code>, <code>sms.dispatched</code>, <code>sms.delivered</code>, <code>sms.undelivered</code>, <code>sms.failed</code>, <code>sms.cancelled</code>, <code>sms.received</code>.</p>
            </body>
            </html>
        """.trimIndent()
        call.respondText(html, ContentType.Text.Html, HttpStatusCode.OK)
    }

    private suspend fun handleOpenApi(call: ApplicationCall) {
        val spec = buildJsonObject {
            put("openapi", "3.0.3")
            put("info", buildJsonObject {
                put("title", "OpenSMS Gateway API")
                put("version", "1.1.0")
                put("description", "Local HTTP SMS API gateway for Android")
            })
            put("components", buildJsonObject {
                put("securitySchemes", buildJsonObject {
                    put("bearerAuth", buildJsonObject {
                        put("type", "http")
                        put("scheme", "bearer")
                    })
                })
            })
            put("paths", buildJsonObject {
                fun op(summary: String, secured: Boolean = true) = buildJsonObject {
                    put("summary", summary)
                    if (secured) {
                        put("security", buildJsonArray { add(buildJsonObject { put("bearerAuth", buildJsonArray {}) }) })
                    }
                    put("responses", buildJsonObject { put("200", buildJsonObject { put("description", "OK") }) })
                }
                put("/health", buildJsonObject { put("get", op("Health check", secured = false)) })
                put("/sms/", buildJsonObject { put("post", op("Legacy synchronous SMS send")) })
                put("/sms/messages", buildJsonObject {
                    put("post", op("Create async SMS message"))
                    put("get", op("List SMS messages"))
                })
                put("/sms/messages/batch", buildJsonObject { put("post", op("Batch create SMS messages")) })
                put("/sms/messages/{id}", buildJsonObject {
                    put("get", op("Get SMS message"))
                    put("delete", op("Delete non-active SMS message"))
                })
                put("/sms/messages/{id}/events", buildJsonObject { put("get", op("Get message status history")) })
                put("/sms/messages/{id}/cancel", buildJsonObject { put("post", op("Cancel scheduled message")) })
                put("/sms/messages/{id}/retry", buildJsonObject { put("post", op("Retry failed/undelivered/cancelled message")) })
                put("/sms/validate", buildJsonObject { put("post", op("Validate number and text/template")) })
                put("/sms/stats", buildJsonObject { put("get", op("Get message statistics")) })
                put("/sms/channel", buildJsonObject { put("get", op("Get telephony channel status")) })
                put("/sms/logs", buildJsonObject { put("get", op("Get server logs")) })
                put("/sms/inbox", buildJsonObject { put("get", op("List incoming SMS")) })
                put("/sms/inbox/sync", buildJsonObject { put("post", op("Sync Android SMS inbox")) })
                put("/sms/inbox/{id}", buildJsonObject {
                    put("get", op("Get incoming SMS"))
                    put("delete", op("Delete stored incoming SMS"))
                })
                put("/sms/webhooks", buildJsonObject {
                    put("post", op("Create webhook subscription"))
                    put("get", op("List webhook subscriptions"))
                })
                put("/sms/webhooks/{id}", buildJsonObject {
                    put("get", op("Get webhook subscription"))
                    put("put", op("Update webhook subscription"))
                    put("patch", op("Partially update webhook subscription"))
                    put("delete", op("Delete webhook subscription"))
                })
                put("/sms/webhooks/{id}/test", buildJsonObject { put("post", op("Test webhook subscription")) })
                put("/sms/templates", buildJsonObject {
                    put("get", op("List templates"))
                    put("post", op("Create template"))
                })
                put("/sms/templates/{id}", buildJsonObject {
                    put("get", op("Get template"))
                    put("put", op("Update template"))
                    put("delete", op("Delete template"))
                })
            })
        }
        respondJson(call, HttpStatusCode.OK, spec)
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

        val rawClientRequestId = item["clientRequestId"]
        val clientRequestId = when (rawClientRequestId) {
            null, is JsonNull -> null
            is JsonPrimitive -> if (rawClientRequestId.isString) rawClientRequestId.content else {
                return null to "Field \"clientRequestId\" must be a string"
            }
            else -> return null to "Field \"clientRequestId\" must be a string"
        }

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
        if (rawList.size > MAX_BATCH_SIZE) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Batch size exceeds maximum of $MAX_BATCH_SIZE") })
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
                    val reqId = (entry["clientRequestId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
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
        val numberRaw = q["number"]
        val number = numberRaw?.let { cleanAndValidatePhone(it) ?: it }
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

    private suspend fun handleDeleteMessage(call: ApplicationCall) {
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
        if (message.status == SmsMessage.STATUS_QUEUED || message.status == SmsMessage.STATUS_SENDING) {
            respondJson(call, HttpStatusCode.Conflict, buildJsonObject {
                put("detail", "Cannot delete a message while it is ${message.status}")
                put("status", message.status)
            })
            return
        }
        store.delete(id)
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("deleted", id) })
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

        val rawSendAt = item["sendAt"]
        if (rawSendAt != null && rawSendAt !is JsonNull) {
            if (rawSendAt !is JsonPrimitive || !rawSendAt.isString ||
                runCatching { Instant.parse(rawSendAt.content) }.isFailure
            ) {
                errors.add("Invalid \"sendAt\" timestamp")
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
            put("sending", counts[SmsMessage.STATUS_SENDING] ?: 0)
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

    private suspend fun handleLogs(call: ApplicationCall) {
        if (!authorize(call)) return
        val reader = logReader ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Logs API is not enabled") })
            return
        }
        val q = call.request.queryParameters
        val limit = (q["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 500)
        val offset = (q["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val all = reader().asReversed()
        val total = all.size
        val paged = if (offset >= total) emptyList() else all.subList(offset, minOf(total, offset + limit))
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("items", json.encodeToJsonElement(paged))
            put("total", total)
            put("limit", limit)
            put("offset", offset)
        })
    }

    // ---------------- Inbox API ----------------

    private suspend fun syncInboxIfPossible(store: InboxStore): Int {
        return try {
            val fresh = transport.readInbox(limit = 200)
            store.mergeFromProvider(fresh)
        } catch (e: Exception) {
            log("Inbox sync failed: ${e.message ?: e}")
            0
        }
    }

    private suspend fun handleSyncInbox(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = inboxStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Inbox API is not enabled") })
            return
        }
        val added = syncInboxIfPossible(store)
        respondJson(call, HttpStatusCode.OK, buildJsonObject {
            put("added", added)
            put("total", store.all().size)
        })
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

    private suspend fun handleDeleteInbox(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = inboxStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Inbox API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        if (!store.delete(id)) {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Inbox message not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, buildJsonObject { put("deleted", id) })
    }

    // ---------------- Webhooks API ----------------

    private fun newWebhookId(): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        val suffix = buildString(16) { repeat(16) { append(chars[random.nextInt(chars.length)]) } }
        return "whk_$suffix"
    }

    private suspend fun parseWebhookEvents(eventsRaw: JsonElement?): Pair<List<String>?, String?> {
        if (eventsRaw == null || eventsRaw is JsonNull) return emptyList<String>() to null
        if (eventsRaw !is JsonArray) return null to "Field \"events\" must be an array"
        val events = mutableListOf<String>()
        for (e in eventsRaw) {
            val ev = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (ev == null || ev !in WEBHOOK_EVENTS) {
                return null to "Unknown webhook event: $ev"
            }
            events.add(ev)
        }
        return events to null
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
        val (events, eventsErr) = parseWebhookEvents(item["events"])
        if (events == null) {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", eventsErr ?: "Invalid events") })
            return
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

    private suspend fun handleGetWebhook(call: ApplicationCall) {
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
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(sub))
    }

    private suspend fun handleUpdateWebhook(call: ApplicationCall) {
        if (!authorize(call)) return
        val store = webhookStore ?: run {
            respondJson(call, HttpStatusCode.NotImplemented, buildJsonObject { put("detail", "Webhooks API is not enabled") })
            return
        }
        val id = call.parameters["id"] ?: ""
        val existing = store.byId(id) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Webhook not found") })
            return
        }
        val item = readJsonObject(call) ?: run {
            respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Invalid JSON body") })
            return
        }

        val newUrl = if (item.containsKey("url")) {
            val u = (item["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (u.isNullOrEmpty()) {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"url\" must be a non-empty string") })
                return
            }
            val wh = webhookDispatcher ?: WebhookDispatcher(store, log, allowPrivate = allowPrivateWebhooks)
            val invalid = wh.validateUrl(u)
            if (invalid != null) {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", invalid) })
                return
            }
            u
        } else {
            existing.url
        }

        val newEvents = if (item.containsKey("events")) {
            val (parsed, err) = parseWebhookEvents(item["events"])
            if (parsed == null) {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", err ?: "Invalid events") })
                return
            }
            parsed
        } else {
            existing.events
        }

        val newSecret = if (item.containsKey("secret")) {
            val secretEl = item["secret"]
            when (secretEl) {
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
        } else {
            existing.secret
        }

        val newActive = if (item.containsKey("active")) {
            val activeEl = item["active"]
            (activeEl as? JsonPrimitive)?.booleanOrNull ?: run {
                respondJson(call, HttpStatusCode.BadRequest, buildJsonObject { put("detail", "Field \"active\" must be a boolean") })
                return
            }
        } else {
            existing.active
        }

        val updated = store.update(
            existing.copy(
                url = newUrl,
                events = newEvents,
                secret = newSecret,
                active = newActive
            )
        ) ?: run {
            respondJson(call, HttpStatusCode.NotFound, buildJsonObject { put("detail", "Webhook not found") })
            return
        }
        respondJson(call, HttpStatusCode.OK, json.encodeToJsonElement(updated))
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
        const val MAX_BATCH_SIZE = 500
        val WEBHOOK_EVENTS = setOf(
            "sms.scheduled",
            "sms.queued",
            "sms.sending",
            "sms.dispatched",
            "sms.delivered",
            "sms.undelivered",
            "sms.failed",
            "sms.cancelled",
            "sms.received"
        )
    }
}
