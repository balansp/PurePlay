package com.pureplay.player.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.service.ReceiverManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DevicesViewModel @Inject constructor(private val receivers: ReceiverManager) : ViewModel() {
    val receiverState = receivers.state
    val discovered = receivers.discovered

    private val _scanning = MutableStateFlow(false)
    val scanning = _scanning.asStateFlow()

    fun refresh(manualHost: String? = null) {
        if (_scanning.value) return
        viewModelScope.launch {
            _scanning.value = true
            try { receivers.refresh(manualHost) } finally { _scanning.value = false }
        }
    }

    fun connect(device: ReceiverDevice) = viewModelScope.launch { receivers.connect(device) }
    fun useLocal() = viewModelScope.launch { receivers.useLocal() }

    companion object {
        private val IPV4 = Regex("""^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$""")
        fun isValidIpv4(s: String) = IPV4.matches(s.trim())
    }
}
