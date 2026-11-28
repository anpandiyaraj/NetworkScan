package com.example.networkscanner.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.networkscanner.model.DeviceType
import com.example.networkscanner.model.NetworkDevice
import com.example.networkscanner.model.NetworkInfo
import com.example.networkscanner.network.NetworkScanner
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ScanUiState(
    val networkInfo: NetworkInfo? = null,
    val devices: List<NetworkDevice> = emptyList(),
    val selectedFilter: DeviceType? = null,
    val isScanning: Boolean = false,
    val progress: Float = 0f,
    val phaseMessage: String = "Ready to scan",
    val errorMessage: String? = null
) {
    val filteredDevices: List<NetworkDevice>
        get() = if (selectedFilter == null) {
            devices
        } else {
            devices.filter { it.deviceType == selectedFilter }
        }
}

class NetworkScannerViewModel(application: Application) : AndroidViewModel(application) {

    private val scanner = NetworkScanner(application.applicationContext)

    private val _uiState = MutableStateFlow(
        ScanUiState(networkInfo = scanner.getActiveNetworkInfo())
    )
    val uiState: StateFlow<ScanUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null

    init {
        startScan()
    }

    fun startScan() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    progress = 0.04f,
                    phaseMessage = "Initializing scanner...",
                    errorMessage = null
                )
            }
            scanner.scanNetwork()
                .catch { e ->
                    _uiState.update {
                        it.copy(
                            isScanning = false,
                            phaseMessage = "Scan failed",
                            errorMessage = e.localizedMessage ?: "Scan failed"
                        )
                    }
                }
                .collect { update ->
                    _uiState.update {
                        it.copy(
                            networkInfo = update.networkInfo,
                            progress = update.progress,
                            phaseMessage = update.phaseMessage,
                            devices = if (update.devices.isNotEmpty() || !update.isScanning) {
                                update.devices
                            } else {
                                it.devices
                            },
                            isScanning = update.isScanning,
                            errorMessage = update.errorMessage
                        )
                    }
                }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _uiState.update {
            it.copy(
                isScanning = false,
                phaseMessage = "Scan stopped · ${it.devices.size} devices found"
            )
        }
    }

    fun selectFilter(type: DeviceType?) {
        _uiState.update { state ->
            state.copy(selectedFilter = if (state.selectedFilter == type) null else type)
        }
    }
}
