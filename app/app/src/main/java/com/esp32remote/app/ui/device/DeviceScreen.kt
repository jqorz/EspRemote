@file:OptIn(ExperimentalMaterial3Api::class)

package com.esp32remote.app.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.esp32remote.app.data.PendingWrites
import com.esp32remote.app.data.RainMakerApi
import com.esp32remote.app.data.RmDevice
import com.esp32remote.app.data.RmNode
import com.esp32remote.app.data.RmParam
import kotlinx.coroutines.flow.collectLatest

private const val REMOVE_TEXT = "设备会从当前账号解除关联。之后要重新使用，需要在设备上长按 BOOT 键 10 秒恢复出厂设置，再重新配网。"

/** One node: every device with its parameters, plus device wide actions. */
@Composable
fun DeviceScreen(
    api: RainMakerApi,
    nodeId: String,
    pending: PendingWrites,
    onBack: () -> Unit,
    viewModel: DeviceViewModel = viewModel(key = nodeId) { DeviceViewModel(api, nodeId, pending) },
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmAction by remember { mutableStateOf<Pair<RmDevice, RmParam>?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collectLatest { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(state.removed) {
        if (state.removed) onBack()
    }

    val node = state.node

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(node?.name ?: "设备") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        if (node == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                if (state.loading) {
                    CircularProgressIndicator()
                } else {
                    Text(state.error ?: "找不到这个设备", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            DeviceList(
                node = node,
                ota = state.ota,
                innerPadding = innerPadding,
                onValue = viewModel::setValue,
                onTrigger = { confirmAction = it },
                onRemove = { confirmRemove = true },
                onCheckOta = viewModel::checkOta,
                onStartOta = viewModel::startOta,
            )
        }
    }

    confirmAction?.let { (service, param) ->
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text(labelOf(param)) },
            text = { Text(actionDescription(param.type)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAction = null
                    viewModel.setValue(service, param, true)
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }) { Text("取消") }
            },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("移除设备") },
            text = { Text(REMOVE_TEXT) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    viewModel.remove()
                }) { Text("移除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("取消") }
            },
        )
    }
}

private fun actionDescription(type: String?): String = when (type) {
    RmTypes.REBOOT -> "设备会立即重启，几秒后重新上线。"
    RmTypes.FACTORY_RESET -> "Wi-Fi 配置和账号关联都会被清除，设备需要重新配网。"
    else -> "设备会忘记当前的 Wi-Fi 并重新进入配网模式。账号关联保留，重新配网后仍在这个账号下。"
}

@Composable
private fun DeviceList(
    node: RmNode,
    ota: OtaUi,
    innerPadding: PaddingValues,
    onValue: (RmDevice, RmParam, Any?) -> Unit,
    onTrigger: (Pair<RmDevice, RmParam>) -> Unit,
    onRemove: () -> Unit,
    onCheckOta: () -> Unit,
    onStartOta: () -> Unit,
) {
    val systemActions = node.services
        .filter { it.type == RmTypes.SYSTEM_SERVICE }
        .flatMap { service ->
            service.params.filter { it.type in RmTypes.TRIGGER_TYPES }.map { service to it }
        }
    val hasOta = node.services.any { it.type == RmTypes.OTA_SERVICE }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!node.connected) {
            item(key = "offline") {
                Text(
                    "设备离线：控制不可用。请确认设备已通电并连上 Wi-Fi。",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        item(key = "info") { InfoCard(node) }
        for (device in node.devices) {
            item(key = "device-${device.name}") {
                Section(device.displayName) {
                    for (param in device.params) {
                        if (controlOf(param) is ParamControl.Hidden) continue
                        ParamRow(
                            param = param,
                            value = node.values[device.name]?.get(param.name),
                            enabled = node.connected,
                            onChange = { value -> onValue(device, param, value) },
                        )
                    }
                }
            }
        }
        if (systemActions.isNotEmpty()) {
            item(key = "system") {
                Section("设备操作") {
                    for ((service, param) in systemActions) {
                        OutlinedButton(
                            onClick = { onTrigger(service to param) },
                            enabled = node.connected,
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) { Text(labelOf(param)) }
                    }
                }
            }
        }
        if (hasOta) {
            item(key = "ota") {
                OtaCard(ota, enabled = node.connected, onCheck = onCheckOta, onStart = onStartOta)
            }
        }
        item(key = "remove") {
            TextButton(onClick = onRemove) {
                Text("从账号中移除设备", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun InfoCard(node: RmNode) {
    Section(if (node.connected) "在线" else "离线") {
        node.model?.let { InfoRow("型号", it) }
        node.firmwareVersion?.let { InfoRow("固件版本", it) }
        SelectionContainer {
            Text(
                node.id,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row {
        Text(label, modifier = Modifier.padding(end = 16.dp))
        Text(value)
    }
}

@Composable
private fun OtaCard(ota: OtaUi, enabled: Boolean, onCheck: () -> Unit, onStart: () -> Unit) {
    Section("固件更新") {
        val info = ota.info
        when {
            ota.running -> {
                Text("正在更新：${otaStatusText(ota.status)}")
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            ota.job != null -> Text("上一次更新：${otaStatusText(ota.status)}")

            info == null -> Text("检查 RainMaker 云端是否为这台设备发布了新固件。")

            !info.available -> Text(info.description.ifBlank { "已是最新版本" })

            else -> {
                Text("有新固件：${info.firmwareVersion ?: "未知版本"}")
                Spacer(Modifier.height(8.dp))
                Button(onClick = onStart, enabled = enabled) { Text("开始更新") }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onCheck, enabled = enabled && !ota.running) { Text("检查更新") }
    }
}

private fun otaStatusText(status: String?): String = when (status) {
    null, "sent" -> "已下发，等待设备开始"
    "in_progress", "running" -> "设备正在安装"
    "success" -> "更新成功，设备重启中"
    "failed" -> "更新失败"
    "rejected" -> "设备拒绝了这次更新"
    else -> status.orEmpty()
}
