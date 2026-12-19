package com.esp32remote.app.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.esp32remote.app.data.OtaInfo
import com.esp32remote.app.data.PendingWrites
import com.esp32remote.app.data.RainMakerApi
import com.esp32remote.app.data.RmDevice
import com.esp32remote.app.data.RmNode
import com.esp32remote.app.data.RmParam
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** OTA job states after which the job does not change any more. */
internal val OTA_FINISHED = setOf("success", "failed", "cancelled", "rejected")

/** State of the firmware update section. */
data class OtaUi(
    val info: OtaInfo? = null,
    /** Job id of the update that was started, or null. */
    val job: String? = null,
    /** Last status the cloud reported for that job. */
    val status: String? = null,
) {
    val running: Boolean get() = job != null && (status ?: "") !in OTA_FINISHED
}

data class DeviceUiState(
    val loading: Boolean = true,
    val node: RmNode? = null,
    val error: String? = null,
    /** The node was removed from the account; the screen should close. */
    val removed: Boolean = false,
    val ota: OtaUi = OtaUi(),
)

/** Shows one node and writes its parameters. */
class DeviceViewModel(
    private val api: RainMakerApi,
    private val nodeId: String,
    private val pending: PendingWrites,
) : ViewModel() {

    private val _ui = MutableStateFlow(DeviceUiState())
    val ui: StateFlow<DeviceUiState> = _ui.asStateFlow()

    /** Short messages for failures. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages: SharedFlow<String> = _messages

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                _ui.update { it.copy(node = api.node(nodeId)?.let(pending::apply), error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "加载设备失败") }
            } finally {
                _ui.update { it.copy(loading = false) }
            }
        }
    }

    /**
     * Writes one parameter. The new value is shown at once and kept until the node confirms
     * it; the values are then asked for again, which also picks up a renamed device.
     */
    fun setValue(device: RmDevice, param: RmParam, value: Any?) {
        val node = _ui.value.node ?: return
        pending.put(nodeId, device.name, param.name, value)
        _ui.update { it.copy(node = node.withValue(device.name, param.name, value)) }
        act {
            api.setParams(nodeId, device.name, mapOf(param.name to value))
            loadValues()
            followUp()
        }
    }

    private suspend fun loadValues() {
        val values = pending.apply(nodeId, api.params(nodeId))
        _ui.update { state -> state.copy(node = state.node?.withValues(values)) }
    }

    /** Asks for the values a few times more, so that the confirmation is seen right away. */
    private fun followUp() {
        viewModelScope.launch {
            for (wait in CONFIRM_DELAYS_MS) {
                delay(wait)
                try {
                    loadValues()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The screen is refreshed when it is shown again.
                }
                if (!pending.isAwaiting) break
            }
        }
    }

    fun remove() {
        act {
            api.removeNode(nodeId)
            _ui.update { it.copy(removed = true) }
        }
    }

    fun checkOta() {
        act {
            val info = api.checkOta(nodeId)
            _ui.update { it.copy(ota = OtaUi(info = info)) }
        }
    }

    /** Starts the available update and follows its progress for a few minutes. */
    fun startOta() {
        val jobId = _ui.value.ota.info?.jobId ?: return
        act {
            api.startOta(nodeId, jobId)
            _ui.update { it.copy(ota = it.ota.copy(job = jobId, status = "sent")) }
            for (poll in 1..OTA_POLLS) {
                delay(OTA_POLL_MS)
                val status = api.otaStatus(nodeId, jobId) ?: continue
                _ui.update { it.copy(ota = it.ota.copy(status = status)) }
                // The node reboots after a successful update; nothing more to follow.
                if (status in OTA_FINISHED) break
            }
        }
    }

    /** Runs one action; on failure the node is fetched again and the error is reported. */
    private fun act(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refresh()
                _messages.tryEmit(e.message ?: "操作失败")
            }
        }
    }

    private companion object {
        val CONFIRM_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L)
        const val OTA_POLL_MS = 5_000L
        const val OTA_POLLS = 36
    }
}
