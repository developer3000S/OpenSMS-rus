package com.example.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.domain.AppConfig
import com.example.network.NetworkInterfaceInfo
import com.example.service.AppContainer
import com.example.service.ServerState
import com.example.service.ServerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SettingsUiState(
    val portText: String = AppConfig.DEFAULT_PORT.toString(),
    val bootAutoStart: Boolean = false,
    val hasApiKey: Boolean = false
)

class MainViewModel(
    private val container: AppContainer,
    private val appContext: Context
) : ViewModel() {

    val serverState: StateFlow<ServerState> = container.serverState
    val networkIps: StateFlow<List<NetworkInterfaceInfo>> = container.networkIps
    val logs: StateFlow<List<String>> = container.logService.logs

    private val _settingsState = MutableStateFlow(loadSettingsState())
    val settingsState: StateFlow<SettingsUiState> = _settingsState.asStateFlow()

    private val _hasSmsPermission = MutableStateFlow(checkSmsPermissions())
    val hasSmsPermission: StateFlow<Boolean> = _hasSmsPermission.asStateFlow()

    init {
        container.refreshNetworkIps()
    }

    private fun loadSettingsState(): SettingsUiState {
        val cfg = container.configStore.getConfig()
        return SettingsUiState(
            portText = cfg.port.toString(),
            bootAutoStart = cfg.boot,
            hasApiKey = container.configStore.hasAnyKey()
        )
    }

    fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    fun checkSmsPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun onPermissionsUpdated() {
        _hasSmsPermission.value = checkSmsPermissions()
        val cfg = container.configStore.getConfig()
        if (cfg.permissions != _hasSmsPermission.value) {
            container.configStore.saveConfig(cfg.copy(permissions = _hasSmsPermission.value))
        }
    }

    fun toggleServer() {
        val current = serverState.value
        if (current.status == ServerStatus.RUNNING || current.status == ServerStatus.STARTING) {
            container.requestStopServer()
        } else {
            val port = container.configStore.getConfig().port
            container.requestStartServer(port)
        }
    }

    fun startServer() {
        val port = container.configStore.getConfig().port
        container.requestStartServer(port)
    }

    fun refreshStatus() {
        container.refreshStatus()
        _settingsState.value = loadSettingsState()
        _hasSmsPermission.value = checkSmsPermissions()
    }

    fun updatePortInput(value: String) {
        val filtered = value.filter { it.isDigit() }
        _settingsState.value = _settingsState.value.copy(portText = filtered)
    }

    fun saveSettings(overrideBoot: Boolean? = null): Boolean {
        val current = container.configStore.getConfig()
        val parsedPort = _settingsState.value.portText.trim().toIntOrNull()
        val validPort = if (parsedPort != null && parsedPort in 1025..65535) {
            parsedPort
        } else {
            return false
        }
        val bootValue = overrideBoot ?: _settingsState.value.bootAutoStart
        val updated = current.copy(port = validPort, boot = bootValue)
        container.configStore.saveConfig(updated)
        _settingsState.value = _settingsState.value.copy(
            portText = validPort.toString(),
            bootAutoStart = bootValue
        )
        if (serverState.value.status == ServerStatus.STOPPED) {
            container.refreshStatus()
        }
        return true
    }

    fun resetSettings() {
        val defaults = AppConfig(permissions = checkSmsPermissions())
        container.configStore.saveConfig(defaults)
        _settingsState.value = _settingsState.value.copy(
            portText = defaults.port.toString(),
            bootAutoStart = defaults.boot
        )
        if (serverState.value.status == ServerStatus.STOPPED) {
            container.refreshStatus()
        }
    }

    fun generateNewApiKey(): String {
        val rawKey = container.configStore.generateNewApiKey()
        _settingsState.value = _settingsState.value.copy(hasApiKey = true)
        return rawKey
    }

    fun refreshLogs() {
        container.logService.refresh()
    }

    fun clearLogs() {
        container.logService.clearLogs()
    }

    class Factory(
        private val container: AppContainer,
        private val appContext: Context
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(container, appContext) as T
        }
    }
}
