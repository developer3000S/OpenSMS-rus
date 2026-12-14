package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.SettingsUiState
import com.example.ui.theme.ActionGreen
import com.example.ui.theme.ActionResetDark

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onPortChanged: (String) -> Unit,
    onSave: (Boolean?) -> Boolean,
    onReset: () -> Unit,
    onGenerateKey: () -> String,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showConfirmDialog by remember { mutableStateOf(false) }
    var generatedRawKey by remember { mutableStateOf<String?>(null) }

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
                .widthIn(max = 600.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Button(
                    onClick = {
                        val saved = onSave(null)
                        val msg = if (saved) {
                            context.getString(R.string.settings_saved)
                        } else {
                            context.getString(R.string.settings_invalid_port)
                        }
                        onShowMessage(msg)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ActionGreen,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("save_settings_button")
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_save))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = {
                        onReset()
                        onShowMessage(context.getString(R.string.settings_reset))
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ActionResetDark,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("reset_settings_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_reset))
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            ListItem(
                leadingContent = {
                    Icon(Icons.Default.RocketLaunch, contentDescription = null)
                },
                headlineContent = {
                    Text(stringResource(R.string.settings_autostart_title))
                },
                supportingContent = {
                    Text(stringResource(R.string.settings_autostart_subtitle))
                },
                trailingContent = {
                    Switch(
                        checked = state.bootAutoStart,
                        onCheckedChange = { checked ->
                            if (onSave(checked)) {
                                onShowMessage(context.getString(R.string.settings_saved))
                            }
                        },
                        modifier = Modifier.testTag("autostart_switch")
                    )
                }
            )

            HorizontalDivider()

            ListItem(
                leadingContent = {
                    Icon(Icons.Default.Dns, contentDescription = null)
                },
                headlineContent = {
                    Text(stringResource(R.string.settings_port_title))
                },
                supportingContent = {
                    Text(stringResource(R.string.settings_port_subtitle))
                },
                trailingContent = {
                    OutlinedTextField(
                        value = state.portText,
                        onValueChange = onPortChanged,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        placeholder = { Text(stringResource(R.string.settings_port_hint)) },
                        modifier = Modifier
                            .width(116.dp)
                            .testTag("port_input")
                    )
                }
            )

            HorizontalDivider()

            ListItem(
                leadingContent = {
                    Icon(Icons.Default.Key, contentDescription = null)
                },
                headlineContent = {
                    Text(stringResource(R.string.settings_apikey_title))
                },
                supportingContent = {
                    Column {
                        Text(stringResource(R.string.settings_apikey_subtitle))
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (state.hasApiKey) {
                                stringResource(R.string.settings_apikey_active)
                            } else {
                                stringResource(R.string.settings_apikey_none)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.hasApiKey) ActionGreen else MaterialTheme.colorScheme.error
                        )
                    }
                },
                trailingContent = {
                    FilledIconButton(
                        onClick = { showConfirmDialog = true },
                        modifier = Modifier.testTag("generate_api_key_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Autorenew,
                            contentDescription = stringResource(R.string.cd_generate_api_key)
                        )
                    }
                }
            )
        }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text(stringResource(R.string.dialog_confirm_key_title)) },
            text = { Text(stringResource(R.string.dialog_confirm_key_message)) },
            dismissButton = {
                TextButton(
                    onClick = { showConfirmDialog = false },
                    modifier = Modifier.testTag("confirm_key_cancel_button")
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDialog = false
                        val rawKey = onGenerateKey()
                        copyKey(context, rawKey)
                        generatedRawKey = rawKey
                    },
                    modifier = Modifier.testTag("confirm_key_generate_button")
                ) {
                    Text(stringResource(R.string.btn_generate))
                }
            }
        )
    }

    val revealKey = generatedRawKey
    if (revealKey != null) {
        AlertDialog(
            onDismissRequest = { generatedRawKey = null },
            title = { Text(stringResource(R.string.dialog_new_key_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.dialog_new_key_message))
                    OutlinedTextField(
                        value = revealKey,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("revealed_api_key_field")
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { generatedRawKey = null },
                    modifier = Modifier.testTag("reveal_key_close_button")
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        copyKey(context, revealKey)
                        onShowMessage(context.getString(R.string.copied_snackbar, "API key"))
                        generatedRawKey = null
                    },
                    modifier = Modifier.testTag("reveal_key_copy_button")
                ) {
                    Text(stringResource(R.string.btn_copy))
                }
            }
        )
    }
}

private fun copyKey(context: Context, key: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("OpenSMS API Key", key))
}
