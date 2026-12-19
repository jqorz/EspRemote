package com.esp32remote.app.provisioning

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Context
import com.espressif.provisioning.DeviceConnectionEvent
import com.espressif.provisioning.ESPConstants
import com.espressif.provisioning.ESPDevice
import com.espressif.provisioning.ESPProvisionManager
import com.espressif.provisioning.WiFiAccessPoint
import com.espressif.provisioning.listeners.BleScanListener
import com.espressif.provisioning.listeners.ProvisionListener
import com.espressif.provisioning.listeners.ResponseListener
import com.espressif.provisioning.listeners.WiFiScanListener
import com.esp32remote.app.data.toStringList
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Something went wrong while talking to a node over Bluetooth. */
class ProvisionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A RainMaker device found by its "PROV_xxxxxx" Bluetooth name. */
class ScannedDevice(
    val name: String,
    val bluetoothDevice: BluetoothDevice,
    /** UUID of the provisioning service, as advertised. */
    val serviceUuid: String,
)

/** What the node reports on its "proto-ver" endpoint once connected. */
class DeviceInfo(
    /** 0, 1 or 2; -1 when the node does not say. */
    val securityVersion: Int,
    val provCapabilities: List<String>,
    val rmakerCapabilities: List<String>,
    val extraCapabilities: List<String>,
) {
    /** False for nodes that advertise "no_pop", or that use Security 0. */
    val requiresPop: Boolean get() = securityVersion != 0 && !provCapabilities.contains("no_pop")

    /** The firmware is built for assisted claiming: the app has to relay the claim. */
    val supportsClaiming: Boolean get() = rmakerCapabilities.contains("claim")

    /** The firmware can sign a cloud challenge instead of using a secret key. */
    val supportsChallengeResponse: Boolean get() = extraCapabilities.contains("ch_resp")

    /** The node can scan for Wi-Fi networks itself. */
    val supportsWifiScan: Boolean get() = provCapabilities.contains("wifi_scan")
}

/** A Wi-Fi network as seen by the node. */
class NodeNetwork(val ssid: String, val rssi: Int, val secure: Boolean)

/**
 * Bluetooth LE side of provisioning, on top of the esp-idf-provisioning-android library
 * that the official RainMaker app uses as well.
 *
 * Needs the BLUETOOTH_SCAN and BLUETOOTH_CONNECT permissions (ACCESS_FINE_LOCATION up to
 * Android 11) before any function is called.
 */
@SuppressLint("MissingPermission")
class Provisioner(private val context: Context) {

    private val manager: ESPProvisionManager by lazy { ESPProvisionManager.getInstance(context) }

    private var device: ESPDevice? = null

    /** Completed when the connection attempt ends. */
    private var connection = CompletableDeferred<Unit>()

    /** Fails the call that is waiting for an answer when the link drops. */
    private val pendingFailure = AtomicReference<(() -> Unit)?>(null)

    /** The library reports connection changes through EventBus. */
    private val connectionEvents = object {
        @Subscribe(threadMode = ThreadMode.MAIN)
        fun onDeviceEvent(event: DeviceConnectionEvent) {
            when (event.eventType) {
                ESPConstants.EVENT_DEVICE_CONNECTED -> connection.complete(Unit)
                ESPConstants.EVENT_DEVICE_CONNECTION_FAILED ->
                    connection.completeExceptionally(ProvisionException("无法连接这台设备，请靠近后重试"))
                ESPConstants.EVENT_DEVICE_DISCONNECTED -> {
                    connection.completeExceptionally(ProvisionException("设备断开了连接"))
                    pendingFailure.getAndSet(null)?.invoke()
                }
            }
        }
    }

    /** Searches for nearby RainMaker nodes that wait for provisioning (the scan lasts about 6 s). */
    suspend fun scan(): List<ScannedDevice> {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter?.isEnabled != true) {
            throw ProvisionException("蓝牙没有打开，请先打开蓝牙")
        }
        val found = LinkedHashMap<String, ScannedDevice>()
        val finished = CompletableDeferred<Unit>()
        val listener = object : BleScanListener {
            override fun scanStartFailed() {
                finished.completeExceptionally(ProvisionException("蓝牙扫描启动失败"))
            }

            override fun onPeripheralFound(device: BluetoothDevice?, scanResult: ScanResult?) {
                val record = scanResult?.scanRecord ?: return
                val name = record.deviceName ?: return
                val serviceUuid = record.serviceUuids?.firstOrNull()?.toString() ?: return
                found.putIfAbsent(name, ScannedDevice(name, device ?: return, serviceUuid))
            }

            override fun scanCompleted() {
                finished.complete(Unit)
            }

            override fun onFailure(e: Exception?) {
                finished.completeExceptionally(ProvisionException("蓝牙扫描失败", e))
            }
        }
        try {
            manager.searchBleEspDevices(DEVICE_PREFIX, listener)
        } catch (e: Exception) {
            throw ProvisionException("蓝牙扫描启动失败：${e.message}", e)
        }
        try {
            withTimeout(SCAN_TIMEOUT_MS) { finished.await() }
        } catch (e: TimeoutCancellationException) {
            // The library did not stop the scan; keep what was found so far.
        } finally {
            runCatching { manager.stopBleScan() }
        }
        return found.values.toList()
    }

    /** Connects to a node found by [scan]. Disconnects a node connected earlier. */
    suspend fun connect(target: ScannedDevice) {
        disconnect()
        val espDevice = manager.createESPDevice(
            ESPConstants.TransportType.TRANSPORT_BLE,
            ESPConstants.SecurityType.SECURITY_2,
        ) ?: throw ProvisionException("无法创建配网连接")

        EventBus.getDefault().register(connectionEvents)
        connection = CompletableDeferred()
        device = espDevice
        espDevice.bluetoothDevice = target.bluetoothDevice
        espDevice.deviceName = target.name
        espDevice.primaryServiceUuid = target.serviceUuid

        espDevice.connectBLEDevice(target.bluetoothDevice, target.serviceUuid)
        try {
            withTimeout(CONNECT_TIMEOUT_MS) { connection.await() }
        } catch (e: TimeoutCancellationException) {
            disconnect()
            throw ProvisionException("连接设备超时，请靠近设备后重试")
        } catch (e: ProvisionException) {
            disconnect()
            throw e
        }
    }

    /** What the connected node reports about itself. */
    fun deviceInfo(): DeviceInfo {
        val espDevice = requireDevice()
        val raw = espDevice.versionInfo ?: throw ProvisionException("读取不到设备的版本信息")
        return parseDeviceInfo(raw, espDevice.deviceCapabilities.orEmpty())
    }

    /**
     * Tells the library how to secure the session. Call this before [initSession]: for
     * Security 2 the proof of possession is the SRP password.
     */
    fun configureSecurity(info: DeviceInfo, pop: String, username: String?) {
        val espDevice = requireDevice()
        when (info.securityVersion) {
            0 -> espDevice.securityType = ESPConstants.SecurityType.SECURITY_0
            1, -1 -> espDevice.securityType = ESPConstants.SecurityType.SECURITY_1
            else -> {
                espDevice.securityType = ESPConstants.SecurityType.SECURITY_2
                val thread = info.provCapabilities.any { it == "thread_scan" || it == "thread_prov" }
                espDevice.userName = username?.takeIf { it.isNotBlank() }
                    ?: if (thread) "threadprov" else "wifiprov"
            }
        }
        espDevice.proofOfPossession = pop
    }

    /** Establishes the encrypted session with the node. */
    suspend fun initSession() {
        val espDevice = requireDevice()
        timed { awaitResponse { espDevice.initSession(it) } }
    }

    /** Writes to a RainMaker specific endpoint (for example "cloud_user_assoc") and returns the answer. */
    suspend fun send(endpoint: String, payload: ByteArray): ByteArray {
        val espDevice = requireDevice()
        return timed { awaitResponse { espDevice.sendDataToCustomEndPoint(endpoint, payload, it) } }
    }

    /** Lets the node scan for Wi-Fi networks. */
    suspend fun scanNetworks(): List<NodeNetwork> {
        val espDevice = requireDevice()
        return timed {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                pendingFailure.set { fail(cont, done, "设备断开了连接") }
                espDevice.scanNetworks(object : WiFiScanListener {
                    override fun onWifiListReceived(wifiList: ArrayList<WiFiAccessPoint>?) {
                        if (done.compareAndSet(false, true)) {
                            pendingFailure.set(null)
                            cont.resume(
                                wifiList.orEmpty()
                                    .filter { it.wifiName.isNotBlank() }
                                    .sortedByDescending { it.rssi }
                                    .map { NodeNetwork(it.wifiName, it.rssi, it.security > 0) },
                            )
                        }
                    }

                    override fun onWiFiScanFailed(e: Exception?) {
                        fail(cont, done, "设备扫描 Wi-Fi 失败", e)
                    }
                })
            }
        }
    }

    /** Sends the Wi-Fi credentials. Returns once the node accepted them and joined the network. */
    suspend fun provision(ssid: String, password: String) {
        val espDevice = requireDevice()
        timed {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                pendingFailure.set { fail(cont, done, "设备断开了连接") }
                espDevice.provision(ssid, password, object : ProvisionListener {
                    override fun createSessionFailed(e: Exception?) {
                        fail(cont, done, "建立安全会话失败", e)
                    }

                    override fun wifiConfigSent() = Unit

                    override fun wifiConfigFailed(e: Exception?) {
                        fail(cont, done, "发送 Wi-Fi 配置失败", e)
                    }

                    override fun wifiConfigApplied() = Unit

                    override fun wifiConfigApplyFailed(e: Exception?) {
                        fail(cont, done, "应用 Wi-Fi 配置失败", e)
                    }

                    override fun provisioningFailedFromDevice(failureReason: ESPConstants.ProvisionFailureReason?) {
                        val reason = when (failureReason) {
                            ESPConstants.ProvisionFailureReason.AUTH_FAILED -> "Wi-Fi 密码不正确"
                            ESPConstants.ProvisionFailureReason.NETWORK_NOT_FOUND -> "设备找不到这个 Wi-Fi 网络（ESP32 只支持 2.4 GHz）"
                            else -> "设备配网失败（$failureReason）"
                        }
                        fail(cont, done, reason)
                    }

                    override fun deviceProvisioningSuccess() {
                        if (done.compareAndSet(false, true)) {
                            pendingFailure.set(null)
                            cont.resume(Unit)
                        }
                    }

                    override fun onProvisioningFailed(e: Exception?) {
                        fail(cont, done, "配网失败", e)
                    }
                })
            }
        }
    }

    /** Releases the Bluetooth connection, if there is one. */
    fun disconnect() {
        if (EventBus.getDefault().isRegistered(connectionEvents)) {
            EventBus.getDefault().unregister(connectionEvents)
        }
        val espDevice = device ?: return
        device = null
        runCatching { espDevice.disconnectDevice() }
    }

    private fun requireDevice(): ESPDevice = device ?: throw ProvisionException("设备没有连接")

    /** Waits for a [ResponseListener] and returns the answer of the node. */
    private suspend fun awaitResponse(start: (ResponseListener) -> Unit): ByteArray =
        suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            pendingFailure.set { fail(cont, done, "设备断开了连接") }
            start(object : ResponseListener {
                override fun onSuccess(returnData: ByteArray?) {
                    if (done.compareAndSet(false, true)) {
                        pendingFailure.set(null)
                        cont.resume(returnData ?: ByteArray(0))
                    }
                }

                override fun onFailure(e: Exception?) {
                    fail(cont, done, "设备拒绝了请求", e)
                }
            })
        }

    private fun fail(cont: CancellableContinuation<*>, done: AtomicBoolean, message: String, cause: Throwable? = null) {
        if (done.compareAndSet(false, true)) {
            pendingFailure.set(null)
            cont.resumeWithException(ProvisionException(message, cause))
        }
    }

    /** Gives [block] a time limit and turns a timeout into a ProvisionException. */
    private suspend inline fun <T> timed(crossinline block: suspend () -> T): T = try {
        withTimeout(CALL_TIMEOUT_MS) { block() }
    } catch (e: TimeoutCancellationException) {
        throw ProvisionException("设备没有回应", e)
    }

    private fun parseDeviceInfo(raw: String, fallbackCapabilities: List<String>): DeviceInfo {
        val json = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw ProvisionException("设备的版本信息无法解析", e)
        }
        val prov = json.optJSONObject("prov")
        val securityVersion = when (val value = prov?.opt("sec_ver")) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull() ?: -1
            else -> -1
        }
        val provCapabilities = prov?.optJSONArray("cap").toStringList().ifEmpty { fallbackCapabilities }
        return DeviceInfo(
            securityVersion = securityVersion,
            provCapabilities = provCapabilities,
            rmakerCapabilities = json.optJSONObject("rmaker")?.optJSONArray("cap").toStringList(),
            extraCapabilities = json.optJSONObject("rmaker_extra")?.optJSONArray("cap").toStringList(),
        )
    }

    private companion object {
        /** RainMaker nodes advertise as "PROV_" plus the last bytes of their address. */
        const val DEVICE_PREFIX = "PROV_"
        const val SCAN_TIMEOUT_MS = 15_000L
        const val CONNECT_TIMEOUT_MS = 20_000L

        /** Upper bound for one exchange with the node. */
        const val CALL_TIMEOUT_MS = 120_000L
    }
}
