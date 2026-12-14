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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.time.Instant

private class FakeSmsTransport : SmsTransport {
    var outcome: DeliveryOutcome? = null

    override suspend fun send(phone: String, message: String): Boolean = true

    override suspend fun sendTracked(phone: String, message: String, trackingId: String): SendResult =
        SendResult(accepted = true, trackable = true)

    override suspend fun pollDelivery(trackingId: String): DeliveryOutcome? = outcome

    override suspend fun channelInfo(): ChannelInfo = ChannelInfo(
        transport = "android",
        ready = true,
        detail = "Test SmsManager"
    )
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
            log = {},
            transport = transport,
            messageStore = messageStore,
            inboxStore = inboxStore,
            templateStore = templateStore,
            webhookStore = webhookStore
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

    private fun http(method: String, path: String, body: String? = null, auth: String? = apiKey): Pair<Int, String> {
        val conn = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("Content-Type", "application/json")
            if (auth != null) setRequestProperty("Authorization", "Bearer $auth")
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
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
        val (legacyCode, legacyBody) = http("POST", "/sms/", """{"number":"+79991234567","text":"Hi"}""")
        assertEquals(200, legacyCode)
        assertEquals("true", json.parseToJsonElement(legacyBody).jsonObject["stat"]?.jsonPrimitive?.content)

        val (unauthCode, _) = http("GET", "/sms/messages", auth = "wrong_key")
        assertEquals(401, unauthCode)

        transport.outcome = DeliveryOutcome.DELIVERED
        val (createCode, createBody) = http(
            "POST",
            "/sms/messages",
            """{"clientRequestId":"req-1","number":"+79991234567","text":"Test"}"""
        )
        assertEquals(202, createCode)
        val id = json.parseToJsonElement(createBody).jsonObject["id"]?.jsonPrimitive?.content
        assertNotNull(id)

        // Idempotent replay
        val (replayCode, replayBody) = http(
            "POST",
            "/sms/messages",
            """{"clientRequestId":"req-1","number":"+79991234567","text":"Test"}"""
        )
        assertEquals(202, replayCode)
        assertEquals(id, json.parseToJsonElement(replayBody).jsonObject["id"]?.jsonPrimitive?.content)

        // Wait for dispatcher delivery poll
        delay(1300)
        val (getCode, getBody) = http("GET", "/sms/messages/$id")
        assertEquals(200, getCode)
        assertEquals("delivered", json.parseToJsonElement(getBody).jsonObject["status"]?.jsonPrimitive?.content)

        // Validate
        val (valCode, valBody) = http("POST", "/sms/validate", """{"number":"+7 (999) 123-45-67","text":"Привет"}""")
        assertEquals(200, valCode)
        assertEquals("UCS-2", json.parseToJsonElement(valBody).jsonObject["encoding"]?.jsonPrimitive?.content)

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

        // Inbox
        inboxStore.mergeFromProvider(
            listOf(IncomingMessage("sms_1", "+79990001122", "Code 1234", Instant.now().toString()))
        )
        val (inboxCode, inboxBody) = http("GET", "/sms/inbox")
        assertEquals(200, inboxCode)
        assertEquals(1, json.parseToJsonElement(inboxBody).jsonObject["items"]?.jsonArray?.size)

        // Scheduled cancel + retry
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
    }
}
