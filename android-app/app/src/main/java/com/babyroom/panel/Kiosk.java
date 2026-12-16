package com.babyroom.panel;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.provider.Settings;

import java.security.MessageDigest;

/**
 * Kiosk ("device owner") mode: the panel is pinned to the screen and cannot be left
 * (no Home, Recents, status bar or lock screen, and the app cannot be uninstalled).
 *
 * Ways out, so the phone is never stuck:
 *  - the hidden settings, after the app password: "temporary exit" or "remove device owner";
 *  - Home Assistant: switch.baby_room_kiosk_lock off (then the settings open once without the password).
 */
final class Kiosk {
    private Kiosk() {}

    static final String ADB_COMMAND = "adb shell dpm set-device-owner com.babyroom.panel/.AdminReceiver";
    private static final long TEMP_UNLOCK_MS = 10 * 60 * 1000L;

    static ComponentName admin(Context c) { return new ComponentName(c, AdminReceiver.class); }

    static DevicePolicyManager dpm(Context c) {
        return (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    static boolean isOwner(Context c) {
        DevicePolicyManager d = dpm(c);
        return d != null && d.isDeviceOwnerApp(c.getPackageName());
    }

    /** Lock wanted now: device owner, lock switched on, and no temporary exit running. */
    static boolean active(Context c) {
        return isOwner(c) && Prefs.kiosk(c) && Prefs.pinHash(c).length() > 0
                && System.currentTimeMillis() > Prefs.tempUnlockUntil(c);
    }

    /** The settings screen asks for the app password whenever one is set (except once after the reset from Home Assistant). */
    static boolean needsPin(Context c) {
        return Prefs.hasPassword(c) && !Prefs.pinBypass(c);
    }

    static String hash(String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(("baby-room:" + pin).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return pin;
        }
    }

    static boolean checkPin(Context c, String pin) {
        String want = Prefs.pinHash(c);
        if (want.length() == 0 || pin == null) return false;
        try { return MessageDigest.isEqual(hash(pin).getBytes("UTF-8"), want.getBytes("UTF-8")); }
        catch (Exception e) { return false; }
    }

    static void startTempUnlock(Context c) { Prefs.setTempUnlockUntil(c, System.currentTimeMillis() + TEMP_UNLOCK_MS); }

    /** Apply the device policies and pin (or unpin) the panel. Call from MainActivity.onResume and after changes. */
    static void apply(Activity a) {
        if (!isOwner(a)) return;
        boolean on = active(a);
        policies(a, on);
        try {
            if (on) {
                if (!inLockTask(a)) a.startLockTask();
            } else if (inLockTask(a)) {
                a.stopLockTask();
            }
        } catch (Exception ignored) {}
    }

    private static void policies(Context c, boolean on) {
        DevicePolicyManager d = dpm(c);
        ComponentName adm = admin(c);
        String pkg = c.getPackageName();
        try { d.setLockTaskPackages(adm, on ? new String[]{pkg} : new String[0]); } catch (Exception ignored) {}
        try { d.setUninstallBlocked(adm, pkg, on); } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= 23) {
            try { d.setKeyguardDisabled(adm, on); } catch (Exception ignored) {}
            try { d.setStatusBarDisabled(adm, on); } catch (Exception ignored) {}
            if (on) {
                // keep the screen on while charging (the panel decides brightness and night mode)
                try {
                    d.setGlobalSetting(adm, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, String.valueOf(
                            BatteryManager.BATTERY_PLUGGED_AC | BatteryManager.BATTERY_PLUGGED_USB));
                } catch (Exception ignored) {}
            }
        }
        // The panel is always the Home app while the lock is on.
        try {
            d.clearPackagePersistentPreferredActivities(adm, pkg);
            if (on) {
                IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
                f.addCategory(Intent.CATEGORY_HOME);
                f.addCategory(Intent.CATEGORY_DEFAULT);
                d.addPersistentPreferredActivity(adm, f, new ComponentName(c, MainActivity.class));
            }
        } catch (Exception ignored) {}
    }

    /** Turn everything off and give up device owner: the phone is ordinary again, the app can be uninstalled. */
    static void release(Activity a) {
        Prefs.setKiosk(a, false);
        try { if (inLockTask(a)) a.stopLockTask(); } catch (Exception ignored) {}
        policies(a, false);
        if (Build.VERSION.SDK_INT >= 23) {
            try { dpm(a).setGlobalSetting(admin(a), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "0"); } catch (Exception ignored) {}
        }
        try { dpm(a).clearDeviceOwnerApp(a.getPackageName()); } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    static boolean inLockTask(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        if (Build.VERSION.SDK_INT >= 23) return am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
        return am.isInLockTaskMode();
    }
}
