package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.network.NetworkInterfaceInfo
import com.example.service.ServerState
import com.example.service.ServerStatus
import com.example.ui.theme.ActionGreen
import com.example.ui.theme.ActionOrange
import com.example.ui.theme.EndpointsCardEmerald
import com.example.ui.theme.StatusCardBodyLight
import com.example.ui.theme.StatusCardNavy
import com.example.ui.theme.StatusCardTitleLight

@Composable
fun HomeScreen(
    serverState: ServerState,
    networkIps: List<NetworkInterfaceInfo>,
    hasApiKey: Boolean,
    hasSmsPermission: Boolean,
    onToggleServer: () -> Unit,
    onRequestPermissions: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val running = serverState.status == ServerStatus.RUNNING
    val busy = serverState.status == ServerStatus.STARTING || serverState.status == ServerStatus.STOPPING

    val statusText = when (serverState.status) {
        ServerStatus.RUNNING -> stringResource(R.string.status_running, serverState.port)
        ServerStatus.STARTING -> stringResource(R.string.status_starting)
        ServerStatus.STOPPING -> stringResource(R.string.status_stopping)
        ServerStatus.BIND_ERROR -> stringResource(R.string.status_bind_error, serverState.port)
        ServerStatus.STOPPED -> stringResource(R.string.status_stopped)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!hasSmsPermission) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = stringResource(R.string.permissions_missing_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onRequestPermissions,
                            modifier = Modifier.testTag("grant_permissions_button")
                        ) {
                            Text(stringResource(R.string.btn_grant_permissions))
                        }
                    }
                }
            }

            if (!hasApiKey) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = stringResource(R.string.api_key_missing_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onNavigateToSettings,
                            modifier = Modifier.testTag("go_to_settings_key_button")
                        ) {
                            Text(stringResource(R.string.btn_go_to_settings))
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = StatusCardNavy),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("server_status_card")
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = stringResource(R.string.home_gateway_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = StatusCardTitleLight,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.home_status_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = StatusCardBodyLight,
                        modifier = Modifier.testTag("server_status_text")
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            onClick = onToggleServer,
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (running) ActionOrange else ActionGreen,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.testTag("toggle_server_button")
                        ) {
                            Icon(
                                imageVector = if (running) Icons.Default.Stop else Icons.Default.PlayArrow,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                            Text(
                                text = if (running) {
                                    stringResource(R.string.btn_stop_server)
                                } else {
                                    stringResource(R.string.btn_start_server)
                                }
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = running) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = EndpointsCardEmerald),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("api_endpoints_card")
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = stringResource(R.string.api_endpoints_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = StatusCardTitleLight,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        EndpointRow(
                            url = "http://127.0.0.1:${serverState.port}/sms",
                            label = stringResource(R.string.endpoint_localhost),
                            onCopy = { url ->
                                copyToClipboard(context, url)
                                onShowMessage(context.getString(R.string.copied_snackbar, url))
                            }
                        )

                        networkIps.forEach { iface ->
                            val label = when (iface.type) {
                                "wifi" -> stringResource(R.string.endpoint_wifi, iface.ifaceName)
                                "ethernet" -> stringResource(R.string.endpoint_ethernet, iface.ifaceName)
                                else -> stringResource(R.string.endpoint_lan, iface.ifaceName)
                            }
                            EndpointRow(
                                url = "http://${iface.ip}:${serverState.port}/sms",
                                label = label,
                                onCopy = { url ->
                                    copyToClipboard(context, url)
                                    onShowMessage(context.getString(R.string.copied_snackbar, url))
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            val docsUrl = "http://127.0.0.1:${serverState.port}/docs"
                            OutlinedButton(
                                onClick = {
                                    copyToClipboard(context, docsUrl)
                                    onShowMessage(context.getString(R.string.copied_snackbar, docsUrl))
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(docsUrl))
                                        )
                                    }
                                },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = Color.White
                                ),
                                modifier = Modifier.testTag("api_docs_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Description,
                                    contentDescription = null
                                )
                                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                                Text(stringResource(R.string.btn_api_docs))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EndpointRow(
    url: String,
    label: String,
    onCopy: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Link,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.75f)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                text = url,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.75f)
            )
        }
        IconButton(
            onClick = { onCopy(url) },
            modifier = Modifier.testTag("copy_endpoint_${label.replace(' ', '_')}")
        ) {
            Icon(
                imageVector = Icons.Default.ContentCopy,
                contentDescription = stringResource(R.string.copy_url_cd, url),
                tint = Color.White.copy(alpha = 0.85f)
            )
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("OpenSMS", text))
}
