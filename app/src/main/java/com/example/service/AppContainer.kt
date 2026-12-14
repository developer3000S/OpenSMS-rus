package com.example.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.data.ConfigStore
import com.example.data.InboxStore
import com.example.data.LogService
import com.example.data.MessageStore
import com.example.data.TemplateStore
import com.example.data.WebhookStore
import com.example.domain.AppConfig
import com.example.network.NetworkInterfaceInfo
import com.example.network.getNetworkIps
import com.example.server.SmsHttpServer
import com.example.sms.AndroidSmsTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class ServerStatus {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    BIND_ERROR
}

data class ServerState(
    val status: ServerStatus = ServerStatus.STOPPED,
    val port: Int = AppConfig.DEFAULT_PORT,
    val error: String? = null
)

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val filesRoot: File = appContext.filesDir

    val configStore = ConfigStore(File(filesRoot, "config"))
    val logService = LogService(File(filesRoot, "logs"))
    private val smsDir = File(filesRoot, "sms")
    val messageStore = MessageStore(smsDir)
    val inboxStore = InboxStore(smsDir)
    val templateStore = TemplateStore(smsDir)
    val webhookStore = WebhookStore(smsDir)
    val smsTransport = AndroidSmsTransport(appContext)

    private val _serverState = MutableStateFlow(
        ServerState(
            status = ServerStatus.STOPPED,
            port = configStore.getConfig().port
        )
    )
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _networkIps = MutableStateFlow<List<NetworkInterfaceInfo>>(emptyList())
    val networkIps: StateFlow<List<NetworkInterfaceInfo>> = _networkIps.asStateFlow()

    private var httpServer: SmsHttpServer? = null

    fun requestStartServer(port: Int? = null) {
        val usePort = port ?: configStore.getConfig().port
        _serverState.value = ServerState(status = ServerStatus.STARTING, port = usePort)
        val intent = Intent(appContext, OpenSmsForegroundService::class.java).apply {
            action = OpenSmsForegroundService.ACTION_START
            putExtra(OpenSmsForegroundService.EXTRA_PORT, usePort)
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun requestStopServer() {
        val currentPort = _serverState.value.port
        _serverState.value = ServerState(status = ServerStatus.STOPPING, port = currentPort)
        val intent = Intent(appContext, OpenSmsForegroundService::class.java).apply {
            action = OpenSmsForegroundService.ACTION_STOP
        }
        appContext.startService(intent)
    }

    suspend fun startHttpServerInternal(port: Int): Result<Int> {
        return try {
            smsTransport.register()
            stopHttpServerOnly()
            val srv = SmsHttpServer(
                configStore = configStore,
                log = { msg -> logService.writeLog(msg) },
                transport = smsTransport,
                messageStore = messageStore,
                inboxStore = inboxStore,
                templateStore = templateStore,
                webhookStore = webhookStore,
                logReader = { logService.getApiLogs() }
            )
            val boundPort = srv.start(port)
            httpServer = srv
            _serverState.value = ServerState(status = ServerStatus.RUNNING, port = boundPort)
            refreshNetworkIps()
            Result.success(boundPort)
        } catch (e: Exception) {
            logService.writeLog("Error while starting the server: ${e.message ?: e}")
            _serverState.value = ServerState(
                status = ServerStatus.BIND_ERROR,
                port = port,
                error = e.message
            )
            Result.failure(e)
        }
    }

    fun stopHttpServerInternal() {
        stopHttpServerOnly()
        smsTransport.unregister()
        _serverState.value = ServerState(
            status = ServerStatus.STOPPED,
            port = configStore.getConfig().port
        )
    }

    private fun stopHttpServerOnly() {
        httpServer?.stop()
        httpServer = null
    }

    fun refreshStatus() {
        val running = httpServer?.isRunning == true
        val configPort = configStore.getConfig().port
        _serverState.value = if (running) {
            ServerState(status = ServerStatus.RUNNING, port = _serverState.value.port)
        } else {
            ServerState(status = ServerStatus.STOPPED, port = configPort)
        }
        refreshNetworkIps()
    }

    fun refreshNetworkIps() {
        _networkIps.value = getNetworkIps()
    }
}
