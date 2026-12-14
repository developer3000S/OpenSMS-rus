package com.example

import com.example.data.ConfigStore
import com.example.data.InboxStore
import com.example.data.MessageStore
import com.example.data.TemplateStore
import com.example.data.WebhookStore
import com.example.domain.ChannelInfo
import com.example.domain.DeliveryOutcome
import com.example.domain.IncomingMessage
import com.example.domain.MessageTemplate
import com.example.domain.SendResult
import com.example.domain.analyzeSmsText
import com.example.domain.cleanAndValidatePhone
import com.example.server.SmsHttpServer
import com.example.sms.SmsTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private class FakeSmsTransport : SmsTransport {
    var outcome: DeliveryOutcome? = null
    var inboxFeed: List<IncomingMessage> = emptyList()
    val incomingFlow = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 16)

    override val incomingMessages = incomingFlow

    override suspend fun send(phone: String, message: String): Boolean = true

    override suspend fun sendTracked(phone: String, message: String, trackingId: String): SendResult =
        SendResult(accepted = true, trackable = true)

    override suspend fun pollDelivery(trackingId: String): DeliveryOutcome? = outcome

    override suspend fun channelInfo(): ChannelInfo = ChannelInfo(
        transport = "android",
        ready = true,
        detail = "Test SmsManager"
    )

    override suspend fun readInbox(limit: Int): List<IncomingMessage> = inboxFeed.take(limit)
}

class SmsServerTest {

    private lateinit var tempDir: File
    private lateinit var configStore: ConfigStore
    private lateinit var messageStore: MessageStore
    private lateinit var inboxStore: InboxStore
    private lateinit var templateStore: TemplateStore
    private lateinit var webhookStore: WebhookStore
    private lateinit var transport: FakeSmsTransport
    private lateinit var server: SmsHttpServer
    private lateinit var apiKey: String
    private val logEntries = CopyOnWriteArrayList<String>()
    private var port: Int = 0
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("opensms_test_").toFile()
        configStore = ConfigStore(File(tempDir, "config"))
        apiKey = configStore.generateNewApiKey()
        val smsDir = File(tempDir, "sms")
        messageStore = MessageStore(smsDir)
        inboxStore = InboxStore(smsDir)
        templateStore = TemplateStore(smsDir)
        webhookStore = WebhookStore(smsDir)
        transport = FakeSmsTransport()
        server = SmsHttpServer(
            configStore = configStore,
            log = { logEntries.add(it) },
            transport = transport,
            messageStore = messageStore,
            inboxStore = inboxStore,
            templateStore = templateStore,
            webhookStore = webhookStore,
            logReader = { logEntries.toList() }
        )
        runBlocking {
            port = server.start(0, host = "127.0.0.1")
        }
    }

    @After
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    private val httpClient = HttpClient.newHttpClient()

    private fun http(
        method: String,
        path: String,
        body: String? = null,
        auth: String? = apiKey,
        targetPort: Int = port
    ): Pair<Int, String> {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:$targetPort$path"))
            .header("Content-Type", "application/json")
        if (auth != null) {
            builder.header("Authorization", "Bearer $auth")
        }
        val publisher = if (body != null) {
            HttpRequest.BodyPublishers.ofString(body, Charsets.UTF_8)
        } else {
            HttpRequest.BodyPublishers.noBody()
        }
        builder.method(method, publisher)
        val resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
        return resp.statusCode() to resp.body()
    }

    @Test
    fun phoneAndTextHelpersWork() {
        assertEquals("+79991234567", cleanAndValidatePhone("+7 (999) 123-45-67"))
        assertNull(cleanAndValidatePhone("12345"))

        val gsm = analyzeSmsText("Hello!")
        assertEquals("GSM-7", gsm.encoding)
        assertEquals(1, gsm.segments)

        val ucs = analyzeSmsText("Привет")
        assertEquals("UCS-2", ucs.encoding)
        assertEquals(1, ucs.segments)

        val tpl = MessageTemplate("tpl_1", "Код {{code}}")
        assertEquals("Код 4821", tpl.render(mapOf("code" to "4821")))
        assertNull(tpl.render(emptyMap()))
    }

    @Test
    fun legacyAndAsyncEndpointsWork() = runBlocking {
        // Health, docs, openapi (public)
        val (healthCode, healthBody) = http("GET", "/health", auth = null)
        assertEquals(200, healthCode)
        val healthObj = json.parseToJsonElement(healthBody).jsonObject
        assertEquals("ok", healthObj["status"]?.jsonPrimitive?.content)
        assertEquals(port, healthObj["port"]?.jsonPrimitive?.int)
        assertTrue(healthObj["transportReady"]?.jsonPrimitive?.boolean == true)

        val (docsCode, docsBody) = http("GET", "/docs", auth = null)
        assertEquals(200, docsCode)
        assertTrue(docsBody.contains("/openapi.json"))

        val (oaCode, oaBody) = http("GET", "/openapi.json", auth = null)
        assertEquals(200, oaCode)
        val oaObj = json.parseToJsonElement(oaBody).jsonObject
        assertEquals("3.0.3", oaObj["openapi"]?.jsonPrimitive?.content)
        assertTrue(oaObj["paths"]!!.jsonObject.containsKey("/sms/logs"))

        val (legacyCode, legacyBody) = http("POST", "/sms/", """{"number":"+79991234567","text":"Hi"}""")
        assertEquals(200, legacyCode)
        assertEquals("true", json.parseToJsonElement(legacyBody).jsonObject["stat"]?.jsonPrimitive?.content)

        val (unauthCode, _) = http("GET", "/sms/messages", auth = "wrong_key")
        assertEquals(401, unauthCode)

        // UTF-8 Cyrillic payload without explicit charset + trailing slash support
        transport.outcome = DeliveryOutcome.DELIVERED
        val (createCode, createBody) = http(
            "POST",
            "/sms/messages/",
            """{"clientRequestId":"req-1","number":"+79991234567","text":"Привет мир"}"""
        )
        assertEquals(202, createCode)
        val createdObj = json.parseToJsonElement(createBody).jsonObject
        val id = createdObj["id"]?.jsonPrimitive?.content
        assertNotNull(id)
        assertEquals("Привет мир", createdObj["text"]?.jsonPrimitive?.content)

        // Idempotent replay
        val (replayCode, replayBody) = http(
            "POST",
            "/sms/messages",
            """{"clientRequestId":"req-1","number":"+79991234567","text":"Привет мир"}"""
        )
        assertEquals(202, replayCode)
        assertEquals(id, json.parseToJsonElement(replayBody).jsonObject["id"]?.jsonPrimitive?.content)

        // Invalid phone filter must return 0 items (not unfiltered list)
        val (invalidFilterCode, invalidFilterBody) = http("GET", "/sms/messages?number=invalid")
        assertEquals(200, invalidFilterCode)
        assertEquals(0, json.parseToJsonElement(invalidFilterBody).jsonObject["total"]?.jsonPrimitive?.int)

        // Wait for dispatcher delivery poll
        delay(1300)
        val (getCode, getBody) = http("GET", "/sms/messages/$id")
        assertEquals(200, getCode)
        assertEquals("delivered", json.parseToJsonElement(getBody).jsonObject["status"]?.jsonPrimitive?.content)

        // Stats include sending field
        val (statsCode, statsBody) = http("GET", "/sms/stats/")
        assertEquals(200, statsCode)
        val statsObj = json.parseToJsonElement(statsBody).jsonObject
        assertTrue(statsObj.containsKey("sending"))
        assertEquals(1, statsObj["delivered"]?.jsonPrimitive?.int)

        // Delete delivered message succeeds
        val (delMsgCode, delMsgBody) = http("DELETE", "/sms/messages/$id")
        assertEquals(200, delMsgCode)
        assertEquals(id, json.parseToJsonElement(delMsgBody).jsonObject["deleted"]?.jsonPrimitive?.content)

        // Validate (valid + invalid sendAt)
        val (valCode, valBody) = http("POST", "/sms/validate", """{"number":"+7 (999) 123-45-67","text":"Привет"}""")
        assertEquals(200, valCode)
        assertEquals("UCS-2", json.parseToJsonElement(valBody).jsonObject["encoding"]?.jsonPrimitive?.content)

        val (badSendAtCode, badSendAtBody) = http(
            "POST",
            "/sms/validate",
            """{"number":"+79991234567","text":"Hi","sendAt":"not-a-date"}"""
        )
        assertEquals(200, badSendAtCode)
        assertFalse(json.parseToJsonElement(badSendAtBody).jsonObject["valid"]!!.jsonPrimitive.boolean)

        // Templates CRUD + message from template
        val (tplCode, tplBody) = http("POST", "/sms/templates", """{"text":"Hi {{name}}!"}""")
        assertEquals(201, tplCode)
        val tplId = json.parseToJsonElement(tplBody).jsonObject["id"]!!.jsonPrimitive.content
        val (tplMsgCode, tplMsgBody) = http(
            "POST",
            "/sms/messages",
            """{"number":"+79991234567","templateId":"$tplId","variables":{"name":"Anna"}}"""
        )
        assertEquals(202, tplMsgCode)
        assertEquals("Hi Anna!", json.parseToJsonElement(tplMsgBody).jsonObject["text"]?.jsonPrimitive?.content)

        // SSRF blocks private webhook IP
        val (whCode, _) = http("POST", "/sms/webhooks", """{"url":"http://192.168.1.1:8080/hook"}""")
        assertEquals(400, whCode)

        // Inbox sync & delete
        transport.inboxFeed = listOf(
            IncomingMessage("sms_1", "+79990001122", "Code 1234", Instant.now().toString())
        )
        val (syncCode, syncBody) = http("POST", "/sms/inbox/sync")
        assertEquals(200, syncCode)
        assertEquals(1, json.parseToJsonElement(syncBody).jsonObject["added"]?.jsonPrimitive?.int)

        val (inboxCode, inboxBody) = http("GET", "/sms/inbox")
        assertEquals(200, inboxCode)
        assertEquals(1, json.parseToJsonElement(inboxBody).jsonObject["items"]?.jsonArray?.size)

        val (delInboxCode, delInboxBody) = http("DELETE", "/sms/inbox/sms_1")
        assertEquals(200, delInboxCode)
        assertEquals("sms_1", json.parseToJsonElement(delInboxBody).jsonObject["deleted"]?.jsonPrimitive?.content)

        // Logs endpoint
        val (logsUnauthCode, _) = http("GET", "/sms/logs", auth = "bad")
        assertEquals(401, logsUnauthCode)
        val (logsCode, logsBody) = http("GET", "/sms/logs/?limit=5")
        assertEquals(200, logsCode)
        assertTrue(json.parseToJsonElement(logsBody).jsonObject["total"]!!.jsonPrimitive.int > 0)

        // Scheduled cancel + retry + delete conflict while queued
        val future = Instant.now().plusSeconds(3600).toString()
        val (_, schedBody) = http(
            "POST",
            "/sms/messages",
            """{"number":"+79991234567","text":"Later","sendAt":"$future"}"""
        )
        val schedId = json.parseToJsonElement(schedBody).jsonObject["id"]!!.jsonPrimitive.content
        val (cancelCode, cancelBody) = http("POST", "/sms/messages/$schedId/cancel")
        assertEquals(200, cancelCode)
        assertEquals("cancelled", json.parseToJsonElement(cancelBody).jsonObject["status"]?.jsonPrimitive?.content)

        val (retryCode, retryBody) = http("POST", "/sms/messages/$schedId/retry")
        assertEquals(202, retryCode)
        val retryObj = json.parseToJsonElement(retryBody).jsonObject
        assertEquals(schedId, retryObj["retryOf"]?.jsonPrimitive?.content)
        assertNotEquals(schedId, retryObj["id"]?.jsonPrimitive?.content)
        assertTrue(retryObj["id"]!!.jsonPrimitive.content.startsWith("msg_"))

        // Delete active queued/sending message should fail with 409 if still in flight
        val activeMsg = com.example.domain.SmsMessage(
            id = "msg_active_queued_test",
            number = "+79991234567",
            text = "Active",
            status = com.example.domain.SmsMessage.STATUS_SENDING,
            segments = 1,
            encoding = "GSM-7",
            createdAt = Instant.now().toString(),
            updatedAt = Instant.now().toString()
        )
        messageStore.add(activeMsg)
        val (conflictDelCode, conflictDelBody) = http("DELETE", "/sms/messages/${activeMsg.id}")
        assertEquals(409, conflictDelCode)
        assertEquals("sending", json.parseToJsonElement(conflictDelBody).jsonObject["status"]?.jsonPrimitive?.content)
    }

    @Test
    fun webhookCrudAndIncomingSmsEventWork() = runBlocking {
        val localDir = Files.createTempDirectory("opensms_wh_test_").toFile()
        val localConfig = ConfigStore(File(localDir, "config"))
        val localKey = localConfig.generateNewApiKey()
        val smsDir = File(localDir, "sms")
        val localInbox = InboxStore(smsDir)
        val localWebhooks = WebhookStore(smsDir)
        val localTransport = FakeSmsTransport()
        val localServer = SmsHttpServer(
            configStore = localConfig,
            log = {},
            transport = localTransport,
            inboxStore = localInbox,
            webhookStore = localWebhooks,
            allowPrivateWebhooks = true
        )
        val localPort = localServer.start(0, host = "127.0.0.1")

        var capturedEvent: String? = null
        var capturedSig: String? = null
        var capturedBody: String? = null
        val receiver = ServerSocket(0)
        val receiverPort = receiver.localPort
        val receiverJob = launch(Dispatchers.IO) {
            try {
                receiver.accept().use { sock ->
                    val input = sock.getInputStream()
                    val headerBuf = java.io.ByteArrayOutputStream()
                    var prev3 = 0
                    var prev2 = 0
                    var prev1 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.write(b)
                        if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                            break
                        }
                        prev3 = prev2
                        prev2 = prev1
                        prev1 = b
                    }
                    val headersText = headerBuf.toByteArray().toString(Charsets.ISO_8859_1)
                    var contentLength = 0
                    for (line in headersText.split("\r\n")) {
                        if (line.startsWith("X-OpenSMS-Event:", ignoreCase = true)) {
                            capturedEvent = line.substringAfter(":").trim()
                        } else if (line.startsWith("X-OpenSMS-Signature:", ignoreCase = true)) {
                            capturedSig = line.substringAfter(":").trim()
                        } else if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(bodyBytes, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    capturedBody = bodyBytes.copyOf(read).toString(Charsets.UTF_8)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                    sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                }
            } catch (_: Exception) {
                // Closed on cleanup
            }
        }

        try {
            val secret = "test-secret"
            val (createCode, createBody) = http(
                "POST",
                "/sms/webhooks",
                """{"url":"http://127.0.0.1:$receiverPort/hook","events":["sms.delivered"],"secret":"$secret","active":false}""",
                auth = localKey,
                targetPort = localPort
            )
            assertEquals(201, createCode)
            val whId = json.parseToJsonElement(createBody).jsonObject["id"]!!.jsonPrimitive.content

            val (getCode, getBody) = http("GET", "/sms/webhooks/$whId", auth = localKey, targetPort = localPort)
            assertEquals(200, getCode)
            assertFalse(json.parseToJsonElement(getBody).jsonObject["active"]!!.jsonPrimitive.boolean)

            val (putCode, putBody) = http(
                "PUT",
                "/sms/webhooks/$whId",
                """{"events":["sms.received"]}""",
                auth = localKey,
                targetPort = localPort
            )
            assertEquals(200, putCode)
            assertEquals(
                "sms.received",
                json.parseToJsonElement(putBody).jsonObject["events"]!!.jsonArray[0].jsonPrimitive.content
            )

            val (patchCode, patchBody) = http(
                "PATCH",
                "/sms/webhooks/$whId",
                """{"active":true}""",
                auth = localKey,
                targetPort = localPort
            )
            assertEquals(200, patchCode)
            assertTrue(json.parseToJsonElement(patchBody).jsonObject["active"]!!.jsonPrimitive.boolean)

            // Wait until SmsHttpServer's incomingMessages collector is subscribed
            withTimeoutOrNull(2000) {
                while (localTransport.incomingFlow.subscriptionCount.value == 0) {
                    delay(10)
                }
            }
            assertTrue(localTransport.incomingFlow.subscriptionCount.value > 0)

            // Emit incoming SMS -> stores in inbox and triggers sms.received webhook
            localTransport.incomingFlow.emit(
                IncomingMessage("sms_live_1", "+79995556677", "Входящий код 9090", Instant.now().toString())
            )

            withTimeoutOrNull(5000) { receiverJob.join() }

            assertEquals("sms.received", capturedEvent)
            assertNotNull(capturedBody)
            val bodyObj = json.parseToJsonElement(capturedBody!!).jsonObject
            assertEquals("sms.received", bodyObj["event"]?.jsonPrimitive?.content)
            assertEquals(
                "Входящий код 9090",
                bodyObj["inboxMessage"]?.jsonObject?.get("body")?.jsonPrimitive?.content
            )

            val mac = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            }
            val expectedSig = "sha256=" + mac.doFinal(capturedBody!!.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            assertEquals(expectedSig, capturedSig)
        } finally {
            receiver.close()
            receiverJob.cancel()
            localServer.stop()
            localDir.deleteRecursively()
        }
    }
}
