package com.babyroom.panel;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Updates from the project's GitHub releases. Asks GitHub for the latest version (nothing about the phone or the
 * baby is sent), downloads the APK only when the user taps "update", checks its SHA-256 and hands it to Android,
 * which itself refuses a file signed with another key.
 */
final class Updater {
    static final String PROJECT = "https://github.com/werewolf6mt/baby_HA";
    static final String RELEASES = PROJECT + "/releases/latest";
    private static final String API = "https://api.github.com/repos/werewolf6mt/baby_HA/releases/latest";
    private static final String FILES = PROJECT + "/releases/download/";
    private static final long DAY = 24 * 3600000L;
    private static final long MAX_APK = 80L << 20;

    static final int IDLE = 0, CHECKING = 1, CURRENT = 2, AVAILABLE = 3, DOWNLOADING = 4, INSTALLING = 5;

    /** What GitHub's reply says about the latest version. */
    static final class Release {
        String version = "", notes = "", url = "", sha256 = "";
        long size;
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    // Touched on the main thread only.
    static int state = IDLE;
    static int percent;
    static String error = "";
    static Release release;
    /** Called on the main thread after every change. */
    static Runnable listener;
    private static BroadcastReceiver result;

    private Updater() {}

    // ------------------------------------------------------------------ settings
    static boolean auto(Context c) { return Prefs.sp(c).getBoolean("update_auto", true); }
    static void setAuto(Context c, boolean on) { Prefs.sp(c).edit().putBoolean("update_auto", on).apply(); }

    /** When the settings open: look for a new version, at most once a day. */
    static void checkDaily(Context c) {
        long ago = System.currentTimeMillis() - Prefs.sp(c).getLong("update_checked", 0);
        if (auto(c) && state == IDLE && (ago < 0 || ago > DAY)) check(c, false);
    }

    static boolean busy() { return state == CHECKING || state == DOWNLOADING || state == INSTALLING; }

    // ------------------------------------------------------------------ pure helpers
    /** 1.10 is newer than 1.9; a leading "v" and anything after the numbers is ignored. */
    static boolean newer(String a, String b) {
        int[] x = numbers(a), y = numbers(b);
        for (int i = 0; i < x.length; i++) if (x[i] != y[i]) return x[i] > y[i];
        return false;
    }

    private static int[] numbers(String v) {
        int[] n = new int[4];
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*[vV]?(\\d{1,6}(?:\\.\\d{1,6}){0,3})").matcher(v == null ? "" : v);
        if (m.find()) {
            String[] p = m.group(1).split("\\.");
            for (int i = 0; i < p.length; i++) n[i] = Integer.parseInt(p[i]);
        }
        return n;
    }

    /** The release text is Arabic, then a "---" line, then English. Without that line, all of it is shown. */
    static String notes(String body, boolean arabic) {
        String[] part = (body == null ? "" : body).replace("\r", "").split("\n-{3,}\\s*\n", 2);
        String s = part.length < 2 || arabic ? part[0] : part[1];
        StringBuilder o = new StringBuilder();
        for (String line : s.split("\n")) {
            line = line.trim();
            if (line.length() == 0 || line.startsWith("#") || line.startsWith("![") || !(line.startsWith("- ") || line.startsWith("* "))) continue;
            o.append(o.length() == 0 ? "" : "\n").append("• ").append(line.substring(2).replace("**", "").replace("`", ""));
        }
        String r = o.toString();
        return r.length() > 1800 ? r.substring(0, 1800) + "…" : r;
    }

    static Release parse(JSONObject o, boolean arabic) {
        Release r = new Release();
        r.version = o.optString("tag_name").replaceFirst("^[vV]", "");
        r.notes = notes(o.optString("body"), arabic);
        JSONArray a = o.optJSONArray("assets");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject f = a.optJSONObject(i);
            if (f == null || !f.optString("name").endsWith(".apk") || !f.optString("browser_download_url").startsWith(FILES)) continue;
            r.url = f.optString("browser_download_url");
            r.size = f.optLong("size");
            String d = f.optString("digest");
            r.sha256 = d.startsWith("sha256:") ? d.substring(7) : "";
            break;
        }
        return r;
    }

    // ------------------------------------------------------------------ check
    static void check(Context context, final boolean manual) {
        if (busy()) return;
        final Context c = context.getApplicationContext();
        set(CHECKING, "");
        new Thread(new Runnable() {
            public void run() {
                Release r = null;
                String err = "";
                try {
                    HttpURLConnection h = open(API);
                    try {
                        h.setRequestProperty("Accept", "application/vnd.github+json");
                        if (h.getResponseCode() != 200) throw new java.io.IOException("HTTP " + h.getResponseCode());
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        InputStream in = h.getInputStream();
                        byte[] buf = new byte[8192];
                        for (int n; (n = in.read(buf)) > 0; ) {
                            bo.write(buf, 0, n);
                            if (bo.size() > 1 << 20) throw new java.io.IOException("too long");
                        }
                        r = parse(new JSONObject(bo.toString("UTF-8")), Prefs.rtl(c));
                    } finally {
                        h.disconnect();
                    }
                } catch (Exception e) {
                    err = Prefs.trs("تعذّر الوصول إلى GitHub. تأكد من الإنترنت وحاول مرة أخرى", "Could not reach GitHub. Check the internet connection and try again");
                }
                final Release fr = r;
                final String fe = err;
                UI.post(new Runnable() {
                    public void run() {
                        if (fr == null) { set(IDLE, manual ? fe : ""); return; }
                        Prefs.sp(c).edit().putLong("update_checked", System.currentTimeMillis()).apply();
                        release = fr;
                        set(newer(fr.version, BuildConfig.VERSION_NAME) ? AVAILABLE : CURRENT, "");
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ download and install
    /** Android 8+: the user must allow this app to install apps, once. */
    static boolean mayInstall(Context c) {
        return Build.VERSION.SDK_INT < 26 || Kiosk.isOwner(c) || c.getPackageManager().canRequestPackageInstalls();
    }

    private static final class Problem extends Exception {
        Problem(String m) { super(m); }
    }

    static void install(Context context) {
        if (state == CHECKING || state == DOWNLOADING || release == null || release.url.length() == 0) return;
        final Context c = context.getApplicationContext();
        final Release r = release;
        percent = 0;
        set(DOWNLOADING, "");
        new Thread(new Runnable() {
            public void run() {
                File f = new File(c.getCacheDir(), "update.apk");
                String err = null;
                try {
                    download(r, f);
                    PackageInfo p = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                    PackageInfo me = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
                    if (p == null || !c.getPackageName().equals(p.packageName) || p.versionCode <= me.versionCode)
                        throw new Problem(Prefs.trs("الملف ليس نسخة أحدث من هذا التطبيق", "The file is not a newer version of this app"));
                    UI.post(new Runnable() { public void run() { set(INSTALLING, ""); } });
                    commit(c, f);
                } catch (Problem e) {
                    err = e.getMessage();
                } catch (Exception e) {
                    err = Prefs.trs("تعذّر تنزيل التحديث. حاول مرة أخرى أو نزّله من صفحة الإصدارات", "Could not download the update. Try again, or get it from the releases page");
                } finally {
                    f.delete();
                }
                if (err != null) fail(err);
            }
        }).start();
    }

    private static void download(Release r, File f) throws Exception {
        HttpURLConnection h = open(r.url);
        try {
            if (h.getResponseCode() != 200) throw new java.io.IOException("HTTP " + h.getResponseCode());
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long got = 0;
            int shown = 0;
            InputStream in = h.getInputStream();
            OutputStream out = new FileOutputStream(f);
            try {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    got += n;
                    if (got > MAX_APK) throw new java.io.IOException("too long");
                    final int p = r.size > 0 ? (int) Math.min(100, got * 100 / r.size) : 0;
                    if (p >= shown + 3) {
                        shown = p;
                        UI.post(new Runnable() { public void run() { percent = p; changed(); } });
                    }
                }
            } finally {
                out.close();
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format(java.util.Locale.US, "%02x", b & 0xFF));
            if (r.size > 0 && got != r.size) throw new java.io.IOException("cut short");
            if (r.sha256.length() > 0 && !r.sha256.equalsIgnoreCase(hex.toString()))
                throw new Problem(Prefs.trs("الملف المنزَّل لا يطابق ملف الإصدار، فلم يُثبَّت", "The downloaded file does not match the release, so it was not installed"));
        } finally {
            h.disconnect();
        }
    }

    private static void commit(final Context c, File f) throws Exception {
        final String action = c.getPackageName() + ".UPDATE_RESULT";
        listen(c, action);
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(f.length());
        int id = pi.createSession(sp);
        PackageInstaller.Session s = pi.openSession(id);
        boolean done = false;
        try {
            OutputStream out = s.openWrite("app", 0, f.length());
            InputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.fsync(out);
            } finally {
                in.close();
                out.close();
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(action).setPackage(c.getPackageName()), flags).getIntentSender());
            done = true;
        } finally {
            if (!done) s.abandon();
            s.close();
        }
    }

    private static synchronized void listen(final Context c, String action) {
        if (result != null) return;
        result = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    try {
                        c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception e) {
                        fail(Prefs.trs("تعذّر فتح شاشة التثبيت", "Could not open the install screen"));
                    }
                } else if (st == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    fail(Prefs.trs("أُلغي التثبيت", "The installation was cancelled"));
                } else if (st == PackageInstaller.STATUS_FAILURE_STORAGE) {
                    fail(Prefs.trs("لا توجد مساحة كافية للتحديث", "Not enough free space for the update"));
                } else if (st == PackageInstaller.STATUS_FAILURE_CONFLICT || st == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
                    fail(Prefs.trs("رفض أندرويد التحديث لأن نسختك موقّعة بمفتاح آخر أو لا تناسب الجهاز", "Android refused the update: your copy is signed with another key, or it does not fit this device"));
                } else if (st != PackageInstaller.STATUS_SUCCESS) {
                    fail(Prefs.trs("لم يكتمل التثبيت", "The installation did not finish"));
                }
            }
        };
        IntentFilter f = new IntentFilter(action);
        // Only the system (through our own PendingIntent) may report the result.
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(result, f, Context.RECEIVER_NOT_EXPORTED);
        else c.registerReceiver(result, f);
    }

    // ------------------------------------------------------------------ small things
    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setRequestProperty("User-Agent", "BabyRoomPanel");
        return h;
    }

    private static void fail(final String msg) {
        UI.post(new Runnable() { public void run() { set(AVAILABLE, msg); } });
    }

    private static void set(int st, String err) {
        state = st;
        error = err;
        changed();
    }

    private static void changed() { if (listener != null) listener.run(); }
}
