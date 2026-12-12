package com.bidr.remote

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.bidr.remote.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var hidController: HidKeyboardController

    private val requestBluetoothPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val allGranted = grants.values.all { it }
            if (allGranted) {
                ensureBluetoothEnabledAndStart()
            } else {
                updateConnectionUi(HidKeyboardController.ConnectionState.Disconnected)
                Toast.makeText(
                    this,
                    getString(R.string.toast_permissions_required),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (hidController.isBluetoothEnabled()) {
                hidController.start()
            } else {
                updateConnectionUi(HidKeyboardController.ConnectionState.Disconnected)
            }
        }

    private val discoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // Ensure HID profile stays active while discoverable for Windows PC pairing.
            if (hidController.hasRequiredPermissions() && hidController.isBluetoothEnabled()) {
                hidController.start()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep OLED screen awake while app is active so HID connection & key capture stay live.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()

        hidController = HidKeyboardController(
            context = this,
            onStateChanged = ::updateConnectionUi
        )

        setupControls()
        updateConnectionUi(HidKeyboardController.ConnectionState.Disconnected)
        checkPermissionsAndInitialize()
    }

    override fun onResume() {
        super.onResume()
        if (hidController.hasRequiredPermissions() && hidController.isBluetoothEnabled()) {
            hidController.start()
        }
    }

    override fun onDestroy() {
        hidController.release()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val scanCode = event?.scanCode ?: 0
        val repeatCount = event?.repeatCount ?: 0
        val mappedHid = mapPhysicalKeyToHid(keyCode, scanCode)

        if (mappedHid != null) {
            // Consume auto-repeat without sending duplicate HID presses.
            if (repeatCount > 0) {
                return true
            }

            val sent = hidController.sendKeyTap(mappedHid)
            triggerButtonHapticForHid(mappedHid)
            updateDiagnosticReadout(
                keyCodeText = "${KeyEvent.keyCodeToString(keyCode)} ($keyCode)",
                scanCodeText = scanCode.toString(),
                hidCode = mappedHid,
                sent = sent
            )
            return true
        }

        // Log unmapped physical keys (excluding auto-repeats) so firmware scanCodes can be verified.
        if (repeatCount == 0 && event != null) {
            updateDiagnosticReadout(
                keyCodeText = "${KeyEvent.keyCodeToString(keyCode)} ($keyCode)",
                scanCodeText = scanCode.toString(),
                hidCode = null,
                sent = false
            )
        }

        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val scanCode = event?.scanCode ?: 0
        if (mapPhysicalKeyToHid(keyCode, scanCode) != null) {
            // Consume key-up so Android's volume UI or default handler never triggers.
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun mapPhysicalKeyToHid(keyCode: Int, scanCode: Int): Byte? = when {
        keyCode == KeyEvent.KEYCODE_VOLUME_UP -> HidDescriptor.KEY_RIGHT_ARROW
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN -> HidDescriptor.KEY_LEFT_ARROW
        scanCode == ESSENTIAL_KEY_SCAN_CODE || keyCode == KeyEvent.KEYCODE_UNKNOWN ->
            HidDescriptor.KEY_SPACE
        else -> null
    }

    private fun setupControls() {
        binding.btnLeftArrow.setOnClickListener { view ->
            handleOnScreenKeyTap(view, HidDescriptor.KEY_LEFT_ARROW, "UI_LEFT_ARROW")
        }

        binding.btnSpacebar.setOnClickListener { view ->
            handleOnScreenKeyTap(view, HidDescriptor.KEY_SPACE, "UI_SPACEBAR")
        }

        binding.btnRightArrow.setOnClickListener { view ->
            handleOnScreenKeyTap(view, HidDescriptor.KEY_RIGHT_ARROW, "UI_RIGHT_ARROW")
        }

        binding.btnReconnect.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!hidController.hasRequiredPermissions()) {
                checkPermissionsAndInitialize()
                return@setOnClickListener
            }
            if (!hidController.isBluetoothEnabled()) {
                ensureBluetoothEnabledAndStart()
                return@setOnClickListener
            }
            val started = hidController.reconnectLastHost()
            if (!started) {
                Toast.makeText(
                    this,
                    getString(R.string.toast_no_saved_host),
                    Toast.LENGTH_SHORT
                ).show()
                showPairedPcSelector()
            }
        }

        binding.btnSelectPc.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!hidController.hasRequiredPermissions()) {
                checkPermissionsAndInitialize()
                return@setOnClickListener
            }
            if (!hidController.isBluetoothEnabled()) {
                ensureBluetoothEnabledAndStart()
                return@setOnClickListener
            }
            showPairedPcSelector()
        }

        binding.btnDiscoverable.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!hidController.hasRequiredPermissions()) {
                checkPermissionsAndInitialize()
                return@setOnClickListener
            }
            val discoverableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_DURATION_SECONDS)
            }
            discoverableLauncher.launch(discoverableIntent)
        }
    }

    private fun handleOnScreenKeyTap(view: View, hidCode: Byte, sourceLabel: String) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val sent = hidController.sendKeyTap(hidCode)
        updateDiagnosticReadout(
            keyCodeText = sourceLabel,
            scanCodeText = "TOUCH",
            hidCode = hidCode,
            sent = sent
        )
    }

    private fun triggerButtonHapticForHid(hidCode: Byte) {
        val targetView: View = when (hidCode) {
            HidDescriptor.KEY_LEFT_ARROW -> binding.btnLeftArrow
            HidDescriptor.KEY_RIGHT_ARROW -> binding.btnRightArrow
            HidDescriptor.KEY_SPACE -> binding.btnSpacebar
            else -> return
        }
        targetView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun checkPermissionsAndInitialize() {
        if (hidController.bluetoothAdapter == null) {
            Toast.makeText(
                this,
                getString(R.string.toast_bluetooth_unsupported),
                Toast.LENGTH_LONG
            ).show()
            return
        }

        if (hidController.hasRequiredPermissions()) {
            ensureBluetoothEnabledAndStart()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestBluetoothPermissions.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                )
            )
        }
    }

    private fun ensureBluetoothEnabledAndStart() {
        if (hidController.isBluetoothEnabled()) {
            hidController.start()
        } else {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    }

    private fun showPairedPcSelector() {
        val hosts = hidController.getPairedHosts()
        if (hosts.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_select_pc_title)
                .setMessage(R.string.dialog_no_paired_devices)
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
            return
        }

        val lastAddress = hidController.getLastHostAddress()
        val labels = hosts.map { host ->
            val savedTag = if (host.address.equals(lastAddress, ignoreCase = true)) " ★" else ""
            "${host.name}$savedTag\n${host.address}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_select_pc_title)
            .setItems(labels) { _, which ->
                hidController.connectToDevice(hosts[which].device)
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun updateConnectionUi(state: HidKeyboardController.ConnectionState) {
        val (statusText, dotColorRes) = when (state) {
            is HidKeyboardController.ConnectionState.Disconnected ->
                getString(R.string.status_disconnected) to R.color.status_disconnected

            is HidKeyboardController.ConnectionState.Advertising ->
                getString(R.string.status_advertising) to R.color.status_advertising

            is HidKeyboardController.ConnectionState.Connecting ->
                getString(R.string.status_connecting, state.hostName.uppercase()) to
                    R.color.status_advertising

            is HidKeyboardController.ConnectionState.Connected ->
                getString(R.string.status_connected, state.hostName.uppercase()) to
                    R.color.status_connected
        }

        binding.tvStatus.text = statusText
        binding.viewStatusDot.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
    }

    private fun updateDiagnosticReadout(
        keyCodeText: String,
        scanCodeText: String,
        hidCode: Byte?,
        sent: Boolean
    ) {
        binding.tvDiagKeyCode.text = keyCodeText
        binding.tvDiagScanCode.text = scanCodeText

        when {
            hidCode == null -> {
                binding.tvDiagHidSent.text = getString(R.string.diag_not_mapped)
                binding.tvDiagHidSent.setTextColor(
                    ContextCompat.getColor(this, R.color.text_muted)
                )
            }

            sent -> {
                binding.tvDiagHidSent.text = HidDescriptor.labelFor(hidCode)
                binding.tvDiagHidSent.setTextColor(
                    ContextCompat.getColor(this, R.color.status_connected)
                )
            }

            else -> {
                binding.tvDiagHidSent.text =
                    getString(R.string.diag_not_connected, HidDescriptor.labelFor(hidCode))
                binding.tvDiagHidSent.setTextColor(
                    ContextCompat.getColor(this, R.color.nothing_red)
                )
            }
        }
    }

    private fun applySystemBarInsets() {
        val initialLeft = binding.rootContainer.paddingLeft
        val initialTop = binding.rootContainer.paddingTop
        val initialRight = binding.rootContainer.paddingRight
        val initialBottom = binding.rootContainer.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                initialLeft + systemBars.left,
                initialTop + systemBars.top,
                initialRight + systemBars.right,
                initialBottom + systemBars.bottom
            )
            insets
        }
    }

    companion object {
        private const val ESSENTIAL_KEY_SCAN_CODE = 250
        private const val DISCOVERABLE_DURATION_SECONDS = 300
    }
}
