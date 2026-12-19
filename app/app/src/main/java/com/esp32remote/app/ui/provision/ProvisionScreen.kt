@file:OptIn(ExperimentalMaterial3Api::class)

package com.esp32remote.app.ui.provision

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.esp32remote.app.data.RainMakerApi
import com.esp32remote.app.provisioning.NodeOnboarding
import com.esp32remote.app.provisioning.Provisioner
import com.esp32remote.app.provisioning.ScannedDevice
import com.esp32remote.app.util.Permissions

/** The "add device" flow: find a node over Bluetooth and bring it into the account. */
@Composable
fun ProvisionScreen(
    ble: Provisioner,
    onboarding: NodeOnboarding,
    api: RainMakerApi,
    userId: String,
    qrText: String?,
    onQrHandled: () -> Unit,
    onScanQr: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val applicationContext = context.applicationContext
    val viewModel: ProvisionViewModel = viewModel {
        ProvisionViewModel(ble, onboarding, api, userId, applicationContext)
    }
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val step = state.step

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.all { it }) viewModel.start()
    }
    fun requestPermissions() {
        val missing = Permissions.missing(context, Permissions.forProvisioning())
        if (missing.isEmpty()) viewModel.start() else permissionLauncher.launch(missing.toTypedArray())
    }

    // Ask for the permissions once; afterwards the screen offers a button to ask again.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            requestPermissions()
        }
    }

    // Result of the QR scanner, when that screen was used.
    LaunchedEffect(qrText) {
        if (qrText != null) {
            onQrHandled()
            viewModel.useQrCode(qrText)
        }
    }

    // Leaving in the middle of the flow would leave the node half provisioned.
    val locked = step is ProvStep.Running && state.error == null && step.current != WAITING_STEP
    BackHandler(enabled = locked) { /* stay */ }
    val leave = {
        if (step is ProvStep.Finished) onDone() else {
            viewModel.cancel()
            onDone()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("添加设备") },
                navigationIcon = {
                    if (!locked) {
                        IconButton(onClick = leave) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding()) {
            when (val current = step) {
                ProvStep.Permissions -> PermissionsPane(state.error, onRequest = ::requestPermissions)

                ProvStep.Scan -> ScanPane(
                    state = state,
                    onRescan = viewModel::scan,
                    onSelect = { viewModel.select(it) },
                    onScanQr = onScanQr,
                )

                is ProvStep.Pop -> PopPane(
                    state = state,
                    deviceName = current.deviceName,
                    onPop = viewModel::setPop,
                    onConnect = viewModel::submitPop,
                    onCancel = leave,
                )

                is ProvStep.Wifi -> WifiPane(
                    state = state,
                    deviceName = current.deviceName,
                    viewModel = viewModel,
                    onCancel = leave,
                )

                is ProvStep.Running -> RunningPane(current, state.error)

                ProvStep.Finished -> FinishedPane(state.warning, onDone = leave)
            }
        }
    }
}

@Composable
private fun ErrorText(text: String?) {
    if (text != null) {
        Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun PermissionsPane(error: String?, onRequest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "添加设备需要“附近设备”和“位置”权限：前者用于通过蓝牙给 ESP32 配网，后者用于读取周围的 Wi-Fi 名称。",
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        ErrorText(error)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRequest) { Text("授予权限") }
    }
}

@Composable
private fun ScanPane(
    state: ProvisionUiState,
    onRescan: () -> Unit,
    onSelect: (ScannedDevice) -> Unit,
    onScanQr: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(
                "给 ESP32 通电，并打开手机的蓝牙。还没有配过网的设备会以 PROV_xxxxxx 的名字出现在下面。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRescan, enabled = !state.scanning && !state.busy) { Text("重新扫描") }
                OutlinedButton(onClick = onScanQr, enabled = !state.scanning && !state.busy) { Text("扫描二维码") }
            }
            if (state.scanning) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            ErrorText(state.error)
        }
        if (state.devices.isEmpty() && !state.scanning && state.error == null) {
            Text(
                "没有发现设备。请确认设备已通电、还没有配过网，并且离手机近一些。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.devices, key = { it.name }) { device ->
                ElevatedCard(onClick = { onSelect(device) }, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(device.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (state.busy) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PopPane(
    state: ProvisionUiState,
    deviceName: String,
    onPop: (String) -> Unit,
    onConnect: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("设备 $deviceName 需要验证 PoP", style = MaterialTheme.typography.titleMedium)
        Text(
            "PoP（Proof of Possession）印在 ESP32 的串口日志里，是一行以 “Proof of possession (PoP) to enter in the phone app:” 开头的字符。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = state.pop,
            onValueChange = onPop,
            label = { Text("PoP") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ErrorText(state.error)
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onConnect,
            enabled = state.pop.isNotBlank() && !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("连接") }
        TextButton(onClick = onCancel) { Text("换一台设备") }
    }
}

@Composable
private fun WifiPane(
    state: ProvisionUiState,
    deviceName: String,
    viewModel: ProvisionViewModel,
    onCancel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("给 $deviceName 配置 Wi-Fi", style = MaterialTheme.typography.titleMedium)
        Text("ESP32 只能连接 2.4 GHz 的网络。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = state.ssid,
            onValueChange = viewModel::setSsid,
            label = { Text("Wi-Fi 名称（SSID）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = viewModel::showNetworks, enabled = !state.busy) { Text("选择网络") }
        OutlinedTextField(
            value = state.password,
            onValueChange = viewModel::setPassword,
            label = { Text("Wi-Fi 密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        ErrorText(state.error)
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = viewModel::startProvisioning,
            enabled = state.canStart,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("开始配网") }
        if (state.busy) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        TextButton(onClick = onCancel) { Text("取消") }
    }

    if (state.showNetworks) {
        NetworkDialog(state, onPick = viewModel::chooseNetwork, onClose = viewModel::closeNetworks)
    }
}

@Composable
private fun NetworkDialog(state: ProvisionUiState, onPick: (String) -> Unit, onClose: () -> Unit) {
    val networks = (state.nodeNetworks + state.phoneNetworks).distinct()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("选择 Wi-Fi 网络") },
        text = {
            if (networks.isEmpty()) {
                Text("没有扫描到网络。请打开手机的定位服务后重试，或者直接填写 Wi-Fi 名称。")
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(networks) { ssid ->
                        TextButton(onClick = { onPick(ssid) }, modifier = Modifier.fillMaxWidth()) {
                            Text(ssid, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun RunningPane(step: ProvStep.Running, error: String?) {
    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Text("正在配网", style = MaterialTheme.typography.titleLarge)
        Text("请保持手机靠近设备，不要离开这个页面。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        for (done in step.done) {
            StepLine("✓", done, MaterialTheme.colorScheme.primary)
        }
        StepLine(if (error == null) "…" else "✕", step.current, MaterialTheme.colorScheme.onSurface)
        ErrorText(error)
    }
}

@Composable
private fun StepLine(mark: String, text: String, color: androidx.compose.ui.graphics.Color) {
    Row(modifier = Modifier.padding(vertical = 6.dp)) {
        Text(mark, color = color)
        Spacer(Modifier.size(12.dp))
        Text(text)
    }
}

@Composable
private fun FinishedPane(warning: String?, onDone: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("配网完成", style = MaterialTheme.typography.titleLarge)
        Text("设备已经归到你的账号下，回到首页就能看到它。", modifier = Modifier.padding(top = 8.dp))
        if (warning != null) {
            Text(
                warning,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onDone) { Text("完成") }
    }
}
