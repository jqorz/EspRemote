package com.esp32remote.app.ui.provision

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.esp32remote.app.data.RainMakerApi
import com.esp32remote.app.provisioning.DeviceInfo
import com.esp32remote.app.provisioning.NodeOnboarding
import com.esp32remote.app.provisioning.ProvisionException
import com.esp32remote.app.provisioning.ProvisionQr
import com.esp32remote.app.provisioning.Provisioner
import com.esp32remote.app.provisioning.ScannedDevice
import com.esp32remote.app.provisioning.parseProvisionQr
import com.esp32remote.app.ui.device.RmTypes
import com.esp32remote.app.util.NearbyWifi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone

/** Where the "add device" flow is. */
sealed interface ProvStep {
    /** Bluetooth and location permissions are needed before anything else. */
    data object Permissions : ProvStep
    data object Scan : ProvStep
    class Pop(val deviceName: String) : ProvStep
    class Wifi(val deviceName: String) : ProvStep
    data class Running(val done: List<String>, val current: String) : ProvStep
    data object Finished : ProvStep
}

data class ProvisionUiState(
    val step: ProvStep = ProvStep.Permissions,
    val scanning: Boolean = false,
    val devices: List<ScannedDevice> = emptyList(),
    val busy: Boolean = false,
    val pop: String = "",
    val ssid: String = "",
    val password: String = "",
    /** Wi-Fi networks seen by the phone. */
    val phoneNetworks: List<String> = emptyList(),
    /** Wi-Fi networks seen by the node itself; empty when it cannot scan. */
    val nodeNetworks: List<String> = emptyList(),
    val showNetworks: Boolean = false,
    val error: String? = null,
    val warning: String? = null,
) {
    val canStart: Boolean get() = !busy && ssid.isNotBlank()
}

/** Name of the step in which the cloud is waited for; leaving before it would orphan the node. */
internal const val WAITING_STEP = "等待设备连上云端"

/**
 * Drives the provisioning of one node over Bluetooth LE:
 * connect, proof of possession, secure session, claiming, association, Wi-Fi, cloud confirmation.
 */
class ProvisionViewModel(
    private val ble: Provisioner,
    private val onboarding: NodeOnboarding,
    private val api: RainMakerApi,
    private val userId: String,
    context: Context,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _ui = MutableStateFlow(ProvisionUiState())
    val ui: StateFlow<ProvisionUiState> = _ui.asStateFlow()

    private var deviceInfo: DeviceInfo? = null
    private var association: NodeOnboarding.Association? = null
    private var qr: ProvisionQr? = null
    private var job: Job? = null

    /** The permissions are in place: look for nodes. */
    fun start() {
        scan()
    }

    fun scan() {
        if (_ui.value.scanning) return
        _ui.update { it.copy(step = ProvStep.Scan, scanning = true, error = null, devices = emptyList()) }
        viewModelScope.launch {
            try {
                val devices = ble.scan()
                _ui.update { it.copy(devices = devices, scanning = false) }
                matchQr(devices)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(scanning = false, error = e.message ?: "扫描失败") }
            }
        }
    }

    /** A QR code was scanned: look for that node and use the PoP from the code. */
    fun useQrCode(raw: String) {
        val parsed = parseProvisionQr(raw)
        if (parsed == null) {
            _ui.update { it.copy(error = "这不是 RainMaker 的配网二维码") }
            return
        }
        qr = parsed
        scan()
    }

    private fun matchQr(devices: List<ScannedDevice>) {
        val code = qr ?: return
        qr = null
        val target = devices.firstOrNull { it.name.equals(code.deviceName, ignoreCase = true) }
        if (target == null) {
            _ui.update { it.copy(error = "没有找到设备 ${code.deviceName}，请确认它已通电并靠近手机") }
        } else {
            select(target, code.pop, code.username)
        }
    }

    /** Connects to a node and asks for the PoP when it needs one. */
    fun select(device: ScannedDevice, pop: String? = null, username: String? = null) {
        task {
            try {
                ble.connect(device)
                val info = ble.deviceInfo()
                deviceInfo = info
                if (info.requiresPop && pop.isNullOrEmpty()) {
                    _ui.update { it.copy(step = ProvStep.Pop(device.name), pop = "") }
                } else {
                    openSession(pop.orEmpty(), username)
                }
            } catch (e: Exception) {
                ble.disconnect()
                throw e
            }
        }
    }

    fun setPop(value: String) = _ui.update { it.copy(pop = value, error = null) }

    fun submitPop() {
        val pop = _ui.value.pop.trim()
        task {
            try {
                openSession(pop, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Most likely a wrong proof of possession: start over with this node.
                ble.disconnect()
                deviceInfo = null
                _ui.update {
                    it.copy(step = ProvStep.Scan, error = "建立安全会话失败：${e.message}。请核对 PoP 后重新选择设备")
                }
            }
        }
    }

    private suspend fun openSession(pop: String, username: String?) {
        val info = deviceInfo ?: throw ProvisionException("设备没有连接")
        ble.configureSecurity(info, pop, username)
        ble.initSession()
        if (info.supportsClaiming) {
            mark("设备登记（claiming）")
            onboarding.claim { text -> _ui.update { s -> s.copy(step = (s.step as? ProvStep.Running)?.copy(current = text) ?: s.step) } }
        }
        _ui.update {
            it.copy(step = ProvStep.Wifi(""), ssid = NearbyWifi.currentSsid(appContext).orEmpty(), password = "", error = null)
        }
    }

    // ---- Wi-Fi -----------------------------------------------------------------------------------

    fun setSsid(value: String) = _ui.update { it.copy(ssid = value, error = null) }

    fun setPassword(value: String) = _ui.update { it.copy(password = value, error = null) }

    fun chooseNetwork(ssid: String) = _ui.update { it.copy(ssid = ssid, showNetworks = false) }

    fun closeNetworks() = _ui.update { it.copy(showNetworks = false) }

    /** Lists the Wi-Fi networks around: as seen by the node when it can scan, and by the phone. */
    fun showNetworks() {
        task {
            val byPhone = NearbyWifi.scan(appContext)
            val byNode = if (deviceInfo?.supportsWifiScan == true) {
                try {
                    ble.scanNetworks().map { it.ssid }.distinct()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            _ui.update { it.copy(phoneNetworks = byPhone, nodeNetworks = byNode, showNetworks = true) }
        }
    }

    fun startProvisioning() {
        val state = _ui.value
        if (state.ssid.isBlank()) {
            _ui.update { it.copy(error = "请填写 Wi-Fi 名称") }
            return
        }
        task { provision(state.ssid.trim(), state.password) }
    }

    private suspend fun provision(ssid: String, password: String) {
        // The association is done once and kept, so that a second password only repeats the Wi-Fi step.
        if (association == null) {
            mark("关联账号")
            association = try {
                if (deviceInfo?.supportsChallengeResponse == true) {
                    onboarding.associateWithChallenge()
                } else {
                    onboarding.associateWithSecret(userId, onboarding.newSecretKey())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ble.disconnect()
                _ui.update { it.copy(step = ProvStep.Scan) }
                throw ProvisionException("关联账号失败：${e.message}", e)
            }
        }

        mark("下发 Wi-Fi 配置")
        try {
            ble.provision(ssid, password)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The node keeps waiting for credentials, so only this step is repeated.
            _ui.update { it.copy(step = ProvStep.Wifi("")) }
            throw e
        }
        ble.disconnect()

        mark(WAITING_STEP)
        val current = association ?: throw ProvisionException("设备没有关联")
        if (!onboarding.awaitCloudConfirmation(current)) {
            _ui.update {
                it.copy(warning = "Wi-Fi 已配置，但云端还没有确认这台设备。设备连上网后会自动出现在列表里，请稍后刷新。")
            }
        }

        // Best effort: schedules of the node run on the time zone of the phone.
        mark("设置时区")
        try {
            applyTimeZone(current.nodeId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A node without the time zone set is still usable.
        }
        _ui.update { it.copy(step = ProvStep.Finished) }
    }

    private suspend fun applyTimeZone(nodeId: String) {
        val timeService = api.node(nodeId)?.services?.firstOrNull { it.type == RmTypes.TIME_SERVICE } ?: return
        val zoneParam = timeService.params.firstOrNull { it.type == RmTypes.TIMEZONE } ?: return
        api.setParams(nodeId, timeService.name, mapOf(zoneParam.name to TimeZone.getDefault().id))
    }

    /** Abandons the flow and releases Bluetooth. */
    fun cancel() {
        job?.cancel()
        job = null
        ble.disconnect()
        qr = null
        association = null
        deviceInfo = null
        _ui.value = ProvisionUiState(step = ProvStep.Scan)
    }

    override fun onCleared() {
        ble.disconnect()
    }

    /** Moves to the progress view; the current step becomes a completed one. */
    private fun mark(title: String) = _ui.update { state ->
        val running = state.step as? ProvStep.Running
        state.copy(step = ProvStep.Running(done = running?.let { it.done + it.current }.orEmpty(), current = title))
    }

    /** Runs one step of the flow while the screen shows that it is busy. */
    private fun task(action: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null) }
        job = viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "出错了，请重试") }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}
