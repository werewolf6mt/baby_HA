package com.babyroom.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.view.WindowManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

/**
 * Differences between Android versions and devices (phones, tablets, Android 5 to the newest),
 * kept in one place.
 */
final class Compat {
    private Compat() {}

    /** The phone's address on the home network (Wi-Fi first, then any other network such as Ethernet), or "". */
    @SuppressWarnings("deprecation")
    static String localIp(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int ip = wm == null || wm.getConnectionInfo() == null ? 0 : wm.getConnectionInfo().getIpAddress();
            if (ip != 0) return String.format(Locale.US, "%d.%d.%d.%d", ip & 0xff, (ip >> 8) & 0xff, (ip >> 16) & 0xff, (ip >> 24) & 0xff);
        } catch (Exception ignored) {}
        String other = "";
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase(Locale.ROOT);
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.startsWith("wlan") || n.startsWith("eth")) return a.getHostAddress();
                    if (other.length() == 0 && !n.startsWith("rmnet") && !n.startsWith("ccmni")) other = a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return other;
    }

    /**
     * Android 10 and newer block apps from opening a screen while they are in the background
     * (after a reboot, when the phone is picked up, ...) unless they may "display over other apps",
     * are the Home app, or are the device owner.
     */
    static boolean needsOverlayPermission() { return Build.VERSION.SDK_INT >= 29; }

    static boolean canOpenFromBackground(Context c) {
        if (!needsOverlayPermission()) return true;
        if (Kiosk.isOwner(c) || isHomeApp(c)) return true;
        try { return Settings.canDrawOverlays(c); } catch (Exception e) { return false; }
    }

    static void requestOverlayPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + a.getPackageName())));
        } catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); } catch (Exception ignored) {}
        }
    }

    static boolean isHomeApp(Context c) {
        try {
            ResolveInfo r = c.getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
            return r != null && r.activityInfo != null && c.getPackageName().equals(r.activityInfo.packageName);
        } catch (Exception e) {
            return false;
        }
    }

    /** Opens a screen from the service; quietly does nothing where Android does not allow it. */
    static void openFromBackground(Context c, Intent i) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { android.util.Log.w("BabyRoom", "cannot open a screen from the background: " + e); }
    }

    /** Full screen up to the edges, also beside a camera cutout (notch) in landscape. */
    static void fullScreen(Activity a) {
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = a.getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            a.getWindow().setAttributes(lp);
        }
    }
}
