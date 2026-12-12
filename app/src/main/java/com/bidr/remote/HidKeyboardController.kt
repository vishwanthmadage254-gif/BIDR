package com.bidr.remote

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Manages the Android BluetoothHidDevice profile lifecycle, SDP registration,
 * auto-reconnection to the last paired PC host, and 8-byte boot keyboard HID reporting.
 */
class HidKeyboardController(
    private val context: Context,
    private val onStateChanged: (ConnectionState) -> Unit
) {

    sealed class ConnectionState {
        data object Disconnected : ConnectionState()
        data object Advertising : ConnectionState()
        data class Connecting(val hostName: String) : ConnectionState()
        data class Connected(val hostName: String, val hostAddress: String) : ConnectionState()
    }

    data class PairedHost(
        val name: String,
        val address: String,
        val device: BluetoothDevice
    )

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hidExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(BluetoothManager::class.java)

    val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedHost: BluetoothDevice? = null

    @Volatile
    private var isAppRegistered: Boolean = false

    @Volatile
    private var isProxyRequested: Boolean = false

    private var currentState: ConnectionState = ConnectionState.Disconnected

    fun hasRequiredPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(Manifest.permission.BLUETOOTH_CONNECT) &&
                hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            true
        }
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    fun isConnected(): Boolean = connectedHost != null && hidDevice != null

    fun getLastHostAddress(): String? = prefs.getString(KEY_LAST_HOST_ADDRESS, null)

    fun getLastHostName(): String? = prefs.getString(KEY_LAST_HOST_NAME, null)

    /**
     * Initializes the BluetoothProfile.HID_DEVICE proxy after permissions and Bluetooth
     * state have been verified.
     */
    fun start() {
        if (!hasRequiredPermissions()) {
            publishState(ConnectionState.Disconnected)
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            publishState(ConnectionState.Disconnected)
            return
        }

        val existingHid = hidDevice
        if (existingHid != null) {
            if (!isAppRegistered) {
                registerHidApp(existingHid)
            } else if (connectedHost == null) {
                attemptAutoReconnect(existingHid, null)
            }
            return
        }

        if (!isProxyRequested) {
            isProxyRequested = true
            val ok = adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE)
            if (!ok) {
                isProxyRequested = false
                publishState(ConnectionState.Disconnected)
            }
        }
    }

    /**
     * Returns all currently bonded Bluetooth devices so the user can manually select a PC host.
     */
    @SuppressLint("MissingPermission")
    fun getPairedHosts(): List<PairedHost> {
        if (!hasRequiredPermissions()) return emptyList()
        val bonded = bluetoothAdapter?.bondedDevices ?: return emptyList()
        return bonded
            .map { device ->
                PairedHost(
                    name = safeDeviceName(device),
                    address = device.address,
                    device = device
                )
            }
            .sortedBy { it.name.lowercase() }
    }

    /**
     * Manually connects to a specific paired BluetoothDevice and persists it as the preferred host.
     */
    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice): Boolean {
        if (!hasRequiredPermissions()) return false
        val hid = hidDevice ?: return false
        if (!isAppRegistered) {
            saveLastHost(device.address, safeDeviceName(device))
            registerHidApp(hid)
            return true
        }

        saveLastHost(device.address, safeDeviceName(device))
        publishState(ConnectionState.Connecting(safeDeviceName(device)))

        // Disconnect any different active host before connecting to the newly selected host.
        val current = connectedHost
        if (current != null && current.address != device.address) {
            hid.disconnect(current)
        }
        return hid.connect(device)
    }

    /**
     * Attempts to reconnect to the last saved PC host MAC address.
     * Returns false if no saved host exists or Bluetooth HID is not ready.
     */
    @SuppressLint("MissingPermission")
    fun reconnectLastHost(): Boolean {
        if (!hasRequiredPermissions()) return false
        val hid = hidDevice
        if (hid == null || !isAppRegistered) {
            start()
            return getLastHostAddress() != null
        }

        val savedAddress = getLastHostAddress() ?: return false
        val target = resolveDeviceByAddress(savedAddress) ?: return false
        publishState(ConnectionState.Connecting(safeDeviceName(target)))
        return hid.connect(target)
    }

    /**
     * Sends an 8-byte HID Key-Down report followed immediately by an 8-byte Key-Up report
     * on a dedicated single-thread executor to preserve strict report ordering with zero UI lag.
     */
    @SuppressLint("MissingPermission")
    fun sendKeyTap(hidCode: Byte): Boolean {
        if (!hasRequiredPermissions()) return false
        val hid = hidDevice ?: return false
        val host = connectedHost ?: return false

        val downReport = HidDescriptor.keyDownReport(hidCode)
        val upReport = HidDescriptor.KEY_UP_REPORT

        hidExecutor.execute {
            val activeHid = hidDevice ?: return@execute
            val activeHost = connectedHost ?: return@execute
            if (activeHost.address != host.address) return@execute
            activeHid.sendReport(activeHost, REPORT_ID_BOOT_KEYBOARD, downReport)
            activeHid.sendReport(activeHost, REPORT_ID_BOOT_KEYBOARD, upReport)
        }
        return true
    }

    /**
     * Cleanly unregisters the HID application and releases the Bluetooth profile proxy.
     */
    @SuppressLint("MissingPermission")
    fun release() {
        val hid = hidDevice
        hidDevice = null
        connectedHost = null
        isProxyRequested = false

        if (hid != null) {
            if (hasRequiredPermissions() && isAppRegistered) {
                try {
                    hid.unregisterApp()
                } catch (_: Exception) {
                    // Ignore teardown races if Bluetooth was already disabled.
                }
            }
            isAppRegistered = false
            bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        }

        hidExecutor.shutdownNow()
        publishState(ConnectionState.Disconnected)
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            val hid = proxy as? BluetoothHidDevice ?: return
            hidDevice = hid
            isProxyRequested = false
            registerHidApp(hid)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hidDevice = null
            connectedHost = null
            isAppRegistered = false
            isProxyRequested = false
            publishState(ConnectionState.Disconnected)
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerHidApp(hid: BluetoothHidDevice) {
        if (!hasRequiredPermissions()) return

        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            HidDescriptor.SDP_NAME,
            HidDescriptor.SDP_DESCRIPTION,
            HidDescriptor.SDP_PROVIDER,
            BluetoothHidDevice.SUBCLASS1_KEYBOARD,
            HidDescriptor.KEYBOARD_REPORT_DESCRIPTOR
        )

        val registeredCallSucceeded = hid.registerApp(
            sdpSettings,
            null,
            null,
            hidExecutor,
            hidCallback
        )

        if (!registeredCallSucceeded) {
            isAppRegistered = false
            publishState(ConnectionState.Disconnected)
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isAppRegistered = registered
            if (!registered) {
                connectedHost = null
                publishState(ConnectionState.Disconnected)
                return
            }

            val hid = hidDevice
            if (hid != null && connectedHost == null) {
                val reconnecting = attemptAutoReconnect(hid, pluggedDevice)
                if (!reconnecting) {
                    publishState(ConnectionState.Advertising)
                }
            } else if (connectedHost == null) {
                publishState(ConnectionState.Advertising)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (device != null) {
                        connectedHost = device
                        val hostName = safeDeviceName(device)
                        saveLastHost(device.address, hostName)
                        publishState(ConnectionState.Connected(hostName, device.address))
                    }
                }

                BluetoothProfile.STATE_CONNECTING -> {
                    val hostName = device?.let { safeDeviceName(it) } ?: "PC"
                    publishState(ConnectionState.Connecting(hostName))
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (device == null || connectedHost?.address == device.address) {
                        connectedHost = null
                    }
                    publishState(
                        if (isAppRegistered) ConnectionState.Advertising
                        else ConnectionState.Disconnected
                    )
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onGetReport(
            device: BluetoothDevice?,
            type: Byte,
            id: Byte,
            bufferSize: Int
        ) {
            if (!hasRequiredPermissions() || device == null) return
            hidDevice?.replyReport(device, type, id, HidDescriptor.KEY_UP_REPORT)
        }

        @SuppressLint("MissingPermission")
        override fun onSetReport(
            device: BluetoothDevice?,
            type: Byte,
            id: Byte,
            data: ByteArray?
        ) {
            if (!hasRequiredPermissions() || device == null) return
            hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }

        @SuppressLint("MissingPermission")
        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            if (!hasRequiredPermissions() || device == null) return
            hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun attemptAutoReconnect(
        hid: BluetoothHidDevice,
        pluggedDevice: BluetoothDevice?
    ): Boolean {
        if (!hasRequiredPermissions()) return false

        val savedAddress = getLastHostAddress()
        val targetDevice = when {
            savedAddress != null -> resolveDeviceByAddress(savedAddress)
            pluggedDevice != null -> pluggedDevice
            else -> null
        } ?: return false

        publishState(ConnectionState.Connecting(safeDeviceName(targetDevice)))
        val initiated = hid.connect(targetDevice)
        if (!initiated) {
            publishState(ConnectionState.Advertising)
        }
        return initiated
    }

    @SuppressLint("MissingPermission")
    private fun resolveDeviceByAddress(address: String): BluetoothDevice? {
        val adapter = bluetoothAdapter ?: return null
        val bondedMatch = adapter.bondedDevices?.firstOrNull {
            it.address.equals(address, ignoreCase = true)
        }
        if (bondedMatch != null) return bondedMatch

        return try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String {
        val name = if (hasRequiredPermissions()) device.name else null
        return name?.takeIf { it.isNotBlank() } ?: device.address
    }

    private fun saveLastHost(address: String, name: String) {
        prefs.edit()
            .putString(KEY_LAST_HOST_ADDRESS, address)
            .putString(KEY_LAST_HOST_NAME, name)
            .apply()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED

    private fun publishState(state: ConnectionState) {
        currentState = state
        mainHandler.post { onStateChanged(state) }
    }

    companion object {
        private const val PREFS_NAME = "bidr_prefs"
        private const val KEY_LAST_HOST_ADDRESS = "last_host_mac_address"
        private const val KEY_LAST_HOST_NAME = "last_host_name"
        private const val REPORT_ID_BOOT_KEYBOARD = 0
    }
}
