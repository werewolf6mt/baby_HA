package com.babyroom.panel;

import android.app.admin.DeviceAdminReceiver;

/**
 * Device admin component. Made "device owner" once over USB:
 *   adb shell dpm set-device-owner com.babyroom.panel/.AdminReceiver
 * which lets the app lock the phone to the panel (kiosk) without root. See {@link Kiosk}.
 */
public class AdminReceiver extends DeviceAdminReceiver {
}
