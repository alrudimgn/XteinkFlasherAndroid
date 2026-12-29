package com.xteink.flasher.ui.viewmodel

import android.app.Application
import android.hardware.usb.UsbDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xteink.flasher.flash.FlashProfile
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
        _state.value = _state.value.copy(
            selectedDevice = device,
            error = null,
            statusText = "Device selected: ${device.deviceName}"
        )
    }

    fun selectProfile(profile: FlashProfile) {
        if (!_state.value.isConnected) _state.value = _state.value.copy(profile = profile)
    }

    fun setBaudRate(baudRate: Int) {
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
        if (_state.value.profile == null) {
            _state.value = _state.value.copy(error = "Select your exact Xteink model first")
            return
        }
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

        val info = cdcDevice.getDeviceInfo()
        _state.value = _state.value.copy(
            cdcDevice = cdcDevice,
            isConnected = true,
            chipInfo = "${info.manufacturerName ?: "?"} ${info.productName ?: "?"} " +
                "(VID:0x${info.vendorId.toString(16).uppercase().padStart(4, '0')} " +
                "PID:0x${info.productId.toString(16).uppercase().padStart(4, '0')})",
            statusText = "Connected",
            error = null
        )
    }

    fun disconnect() {
        _state.value.cdcDevice?.close()
        _state.value = ConnectionState(
            devices = _state.value.devices,
            baudRate = _state.value.baudRate,
            profile = _state.value.profile,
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
