package com.bidr.remote

/**
 * Standard USB/Bluetooth HID Boot Keyboard descriptor (8-byte input report, no Report ID)
 * and HID Usage Page 0x07 key codes used by BIDR (Bluetooth HID Remote).
 */
object HidDescriptor {

    const val SDP_NAME = "BIDR"
    const val SDP_DESCRIPTION = "Zero-server Bluetooth HID Media Keyboard"
    const val SDP_PROVIDER = "BIDR"

    // HID Usage Page 0x07 (Keyboard/Keypad) key codes
    const val KEY_SPACE: Byte = 0x2C
    const val KEY_RIGHT_ARROW: Byte = 0x4F
    const val KEY_LEFT_ARROW: Byte = 0x50

    // Standard 8-byte boot keyboard release report: [modifier, reserved, k1..k6]
    val KEY_UP_REPORT: ByteArray = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)

    /**
     * Standard 8-byte Boot Keyboard HID Report Descriptor:
     * - Usage Page: Generic Desktop (0x01)
     * - Usage: Keyboard (0x06)
     * - Input: 1 modifier byte + 1 reserved byte + 6 keycode bytes = 8 bytes
     * - Output: 5 LED bits + 3 padding bits = 1 byte
     */
    val KEYBOARD_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05.toByte(), 0x01.toByte(), // Usage Page (Generic Desktop)
        0x09.toByte(), 0x06.toByte(), // Usage (Keyboard)
        0xA1.toByte(), 0x01.toByte(), // Collection (Application)

        // Modifier byte (Left Ctrl .. Right GUI)
        0x05.toByte(), 0x07.toByte(), //   Usage Page (Key Codes)
        0x19.toByte(), 0xE0.toByte(), //   Usage Minimum (224)
        0x29.toByte(), 0xE7.toByte(), //   Usage Maximum (231)
        0x15.toByte(), 0x00.toByte(), //   Logical Minimum (0)
        0x25.toByte(), 0x01.toByte(), //   Logical Maximum (1)
        0x75.toByte(), 0x01.toByte(), //   Report Size (1)
        0x95.toByte(), 0x08.toByte(), //   Report Count (8)
        0x81.toByte(), 0x02.toByte(), //   Input (Data, Variable, Absolute)

        // Reserved byte
        0x95.toByte(), 0x01.toByte(), //   Report Count (1)
        0x75.toByte(), 0x08.toByte(), //   Report Size (8)
        0x81.toByte(), 0x01.toByte(), //   Input (Constant)

        // LED Output report (5 bits: Num, Caps, Scroll, Compose, Kana)
        0x95.toByte(), 0x05.toByte(), //   Report Count (5)
        0x75.toByte(), 0x01.toByte(), //   Report Size (1)
        0x05.toByte(), 0x08.toByte(), //   Usage Page (LEDs)
        0x19.toByte(), 0x01.toByte(), //   Usage Minimum (1)
        0x29.toByte(), 0x05.toByte(), //   Usage Maximum (5)
        0x91.toByte(), 0x02.toByte(), //   Output (Data, Variable, Absolute)

        // LED Output padding (3 bits)
        0x95.toByte(), 0x01.toByte(), //   Report Count (1)
        0x75.toByte(), 0x03.toByte(), //   Report Size (3)
        0x91.toByte(), 0x01.toByte(), //   Output (Constant)

        // Key array (6-key rollover)
        0x95.toByte(), 0x06.toByte(), //   Report Count (6)
        0x75.toByte(), 0x08.toByte(), //   Report Size (8)
        0x15.toByte(), 0x00.toByte(), //   Logical Minimum (0)
        0x25.toByte(), 0x65.toByte(), //   Logical Maximum (101)
        0x05.toByte(), 0x07.toByte(), //   Usage Page (Key Codes)
        0x19.toByte(), 0x00.toByte(), //   Usage Minimum (0)
        0x29.toByte(), 0x65.toByte(), //   Usage Maximum (101)
        0x81.toByte(), 0x00.toByte(), //   Input (Data, Array)

        0xC0.toByte()                 // End Collection
    )

    fun keyDownReport(hidCode: Byte): ByteArray =
        byteArrayOf(0, 0, hidCode, 0, 0, 0, 0, 0)

    fun labelFor(hidCode: Byte): String = when (hidCode) {
        KEY_RIGHT_ARROW -> "RIGHT ARROW (0x4F)"
        KEY_LEFT_ARROW -> "LEFT ARROW (0x50)"
        KEY_SPACE -> "SPACEBAR (0x2C)"
        else -> String.format("0x%02X", hidCode.toInt() and 0xFF)
    }
}
