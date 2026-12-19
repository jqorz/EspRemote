package com.esp32remote.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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

data class HomeUiState(
    /** True until the first list of nodes arrived. */
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val email: String? = null,
    val nodes: List<RmNode> = emptyList(),
    val error: String? = null,
)

/** Lists the nodes of the user and switches them. */
class HomeViewModel(
    private val api: RainMakerApi,
    private val pending: PendingWrites,
) : ViewModel() {

    private val _ui = MutableStateFlow(HomeUiState())
    val ui: StateFlow<HomeUiState> = _ui.asStateFlow()

    /** Short messages for failures that do not fit on a node card. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages: SharedFlow<String> = _messages

    init {
        refresh()
        // The mail address is only shown in the top bar; failing to get it is not an error.
        viewModelScope.launch {
            runCatching { api.userInfo().email }
                .onSuccess { email -> _ui.update { it.copy(email = email) } }
        }
    }

    fun refresh() {
        if (_ui.value.refreshing) return
        _ui.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: "加载设备列表失败") }
            } finally {
                _ui.update { it.copy(loading = false, refreshing = false) }
            }
        }
    }

    private suspend fun load() {
        // Values written a moment ago are kept until the node confirms them.
        val nodes = pending.apply(api.nodes())
        _ui.update { it.copy(nodes = nodes, error = null) }
    }

    /**
     * Switches one channel. The card shows the new state at once and keeps it until the node
     * confirms it; if the cloud does not accept the write the list is fetched again, which
     * restores the real state.
     */
    fun setPower(node: RmNode, device: RmDevice, param: RmParam, power: Boolean) {
        pending.put(node.id, device.name, param.name, power)
        _ui.update { state ->
            state.copy(nodes = state.nodes.map { if (it.id == node.id) it.withValue(device.name, param.name, power) else it })
        }
        viewModelScope.launch {
            try {
                api.setParams(node.id, device.name, mapOf(param.name to power))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pending.remove(node.id, device.name, param.name)
                refresh()
                _messages.tryEmit(e.message ?: "切换失败")
                return@launch
            }
            followUp()
        }
    }

    /** Asks for the node a few times more, so that the confirmation is seen before the next poll. */
    private fun followUp() {
        viewModelScope.launch {
            for (wait in CONFIRM_DELAYS_MS) {
                delay(wait)
                try {
                    load()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The next poll reports the problem.
                }
                if (!pending.isAwaiting) break
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            // RainMakerApi drops the local session even when the cloud cannot be reached.
            runCatching { api.logout() }
        }
    }

    private companion object {
        val CONFIRM_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L)
    }
}
