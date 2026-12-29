package com.xteink.flasher.ui.viewmodel

import android.app.Application
import android.hardware.usb.UsbDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xteink.flasher.flash.FlashProfile
import com.xteink.flasher.flash.EspChip
import com.xteink.flasher.flash.FlashEngine
import com.xteink.flasher.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.usb.UsbDeviceWatcher
import com.xteink.flasher.usb.UsbSerialManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ConnectionState(
    val devices: List<UsbDevice> = emptyList(),
    val selectedDevice: UsbDevice? = null,
    val cdcDevice: CdcAcmDevice? = null,
    val baudRate: Int = 460800,
    val profile: FlashProfile? = null,
    val detectedChip: EspChip? = null,
    val detectedProfile: FlashProfile? = null,
    val isProbing: Boolean = false,
    val isConnected: Boolean = false,
    val chipInfo: String? = null,
    val error: String? = null,
    val statusText: String = "Not connected"
)

class ConnectionViewModel(application: Application) : AndroidViewModel(application) {

    private val usbManager = UsbSerialManager(application)
    val watcher = UsbDeviceWatcher(application)

    private val _state = MutableStateFlow(ConnectionState())
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    init {
        watcher.register()
        viewModelScope.launch {
            watcher.attachedDevices.collect { devices ->
                _state.value = _state.value.copy(devices = devices)
            }
        }
    }

    fun selectDevice(device: UsbDevice) {
        if (_state.value.isProbing || _state.value.isConnected) return
        _state.value = _state.value.copy(
            selectedDevice = device,
            error = null,
            statusText = "Device selected: ${device.deviceName}"
        )
    }

    fun selectProfile(profile: FlashProfile?) {
        val current = _state.value
        if (current.isProbing || current.detectedProfile != null) return
        if (current.isConnected && (profile == null || profile.chip != current.detectedChip)) return
        _state.value = current.copy(profile = profile)
    }

    fun setBaudRate(baudRate: Int) {
        if (_state.value.isProbing || _state.value.isConnected) return
        _state.value = _state.value.copy(baudRate = baudRate)
    }

    fun requestPermission() {
        val device = _state.value.selectedDevice ?: return
        viewModelScope.launch {
            val granted = usbManager.requestPermissionAsync(device)
            if (granted) {
                _state.value = _state.value.copy(
                    statusText = "Permission granted",
                    error = null
                )
            } else {
                _state.value = _state.value.copy(
                    error = "USB permission denied",
                    statusText = "Permission denied"
                )
            }
        }
    }

    fun openDevice() {
        val device = _state.value.selectedDevice ?: return
        if (_state.value.isProbing || _state.value.isConnected) return
        if (!usbManager.hasPermission(device)) {
            _state.value = _state.value.copy(error = "No USB permission")
            return
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            _state.value = _state.value.copy(error = "Failed to open USB device")
            return
        }

        val cdcDevice = CdcAcmDevice(device, connection)
        if (!cdcDevice.open()) {
            connection.close()
            _state.value = _state.value.copy(
                error = "Failed to claim CDC ACM interface. Is the device connected?"
            )
            return
        }

        val chosen = _state.value.profile
        val baud = _state.value.baudRate
        _state.value = _state.value.copy(isProbing = true, statusText = "Detecting chip and reader hardware (I2C)...", error = null)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    // Temporary engine is used for read-only identification; its profile is not used.
                    val probe = FlashEngine(cdcDevice, Logger(), baud, chosen ?: FlashProfile.X4)
                    probe.reconnectHandler = usbManager::waitForReenumeration
                    probe.identify {}
                }
                if (result.conflict) throw IllegalStateException("Conflicting hardware and factory identity")
                if (chosen != null && (chosen.chip != result.chip ||
                            (result.profile != null && result.profile != chosen))) {
                    throw IllegalStateException("Selected model conflicts with the ROM/hardware identification")
                }
                _state.value = _state.value.copy(
                    cdcDevice = cdcDevice,
                    profile = result.profile ?: chosen,
                    detectedChip = result.chip,
                    detectedProfile = result.profile,
                    isConnected = true,
                    isProbing = false,
                    chipInfo = result.chip.displayName + (result.prefix?.let { " | Factory prefix: $it" } ?: "") + " | " + result.evidence,
                    statusText = if (result.profile != null) "Model detected (hardware/factory evidence)"
                        else if (chosen != null) "Chip verified; model manually selected"
                        else "Chip verified; choose your exact model",
                    error = null
                )
            } catch (e: Exception) {
                withContext(Dispatchers.IO + NonCancellable) {
                    try { cdcDevice.resetDevice() } catch (_: Exception) {}
                    try { cdcDevice.close() } catch (_: Exception) {}
                }
                _state.value = _state.value.copy(
                    cdcDevice = null, isConnected = false, isProbing = false,
                    error = e.message ?: "Identification failed", statusText = "Identification failed"
                )
            }
        }
    }

    fun disconnect() {
        if (_state.value.isProbing) return
        _state.value.cdcDevice?.let {
            try { if (it.romSessionReady) it.resetDevice() } catch (_: Exception) {}
            it.close()
        }
        _state.value = ConnectionState(
            devices = _state.value.devices,
            baudRate = _state.value.baudRate,
            statusText = "Disconnected"
        )
    }

    fun refreshDevices() {
        watcher.refreshDeviceList()
    }

    override fun onCleared() {
        watcher.unregister()
        _state.value.cdcDevice?.close()
        super.onCleared()
    }
}
