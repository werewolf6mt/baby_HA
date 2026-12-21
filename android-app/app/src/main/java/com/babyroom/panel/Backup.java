package com.babyroom.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The app's settings as a JSON file the user keeps, and back.
 * Left out on purpose: the Home Assistant sign-in, the app password, the lock and the ESPHome key,
 * so the file holds no secrets and restoring one cannot weaken the device's protection.
 */
final class Backup {
    private Backup() {}

    static final int FORMAT = 1;
    static final int MAX_BYTES = 64 * 1024;
    private static final String APP = "com.babyroom.panel";
    private static final String[] FLAGS = {"saver", "pickup", "cry_on", "cry_soothe", "hijri", "night_auto"};

    static String fileName() {
        return "baby-room-backup-" + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ".json";
    }

    static JSONObject create(Context c) throws Exception {
        SharedPreferences p = Prefs.sp(c);
        JSONObject s = new JSONObject();
        s.put("base_url", Prefs.baseUrl(c)).put("page", Prefs.page(c)).put("device_name", Prefs.deviceName(c));
        s.put("baby_name", p.getString("baby_name", "")).put("birth", Prefs.birth(c));
        s.put("lang", Prefs.lang(c)).put("theme", Prefs.theme(c)).put("saver_style", Prefs.saverStyle(c));
        s.put("date_fmt", Prefs.dateFmt(c)).put("month_set", Prefs.monthSet(c));
        s.put("size_unit", Prefs.sizeUnit(c)).put("temp_unit", Prefs.tempUnit(c));
        s.put("saver", Prefs.saver(c)).put("pickup", Prefs.wakeOnPickup(c)).put("hijri", Prefs.hijri(c));
        s.put("cry_on", Prefs.cryOn(c)).put("cry_soothe", Prefs.autoSoothe(c)).put("cry_sens", Prefs.crySensitivity(c));
        s.put("saver_min", (double) Prefs.saverMinutes(c)).put("brightness", (double) Prefs.brightness(c)).put("volume", (double) Prefs.volume(c));
        s.put("night_auto", Prefs.nightAuto(c)).put("night_from", Prefs.nightFrom(c)).put("night_to", Prefs.nightTo(c));
        s.put("sound_last", Prefs.lastSound(c));
        for (String k : Prefs.ELEMENTS) s.put("show_" + k, Prefs.shown(c, k));
        for (String[] r : Prefs.ROLES) s.put("ent_" + r[0], p.getString("ent_" + r[0], ""));   // "" = not chosen
        s.put("extras", Prefs.extras(c));
        return new JSONObject().put("app", APP).put("format", FORMAT).put("version", BuildConfig.VERSION_NAME)
                .put("created", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()))
                .put("settings", s);
    }

    /** Reads the file's text. Throws Bad with a message for the user. */
    static JSONObject parse(Context c, String text) throws Bad {
        JSONObject o = null;
        try { o = new JSONObject(text.startsWith("\uFEFF") ? text.substring(1) : text); } catch (Exception ignored) {}
        if (o == null || !APP.equals(o.optString("app")) || o.optJSONObject("settings") == null)
            throw new Bad(Prefs.tr(c, "هذا الملف ليس نسخة احتياطية من تطبيق غرفة طفلي", "This file is not a Baby's Room backup"));
        if (o.optInt("format", 0) > FORMAT)
            throw new Bad(Prefs.tr(c, "هذه النسخة من إصدار أحدث من التطبيق. حدّث التطبيق أولاً", "This backup is from a newer version of the app. Update the app first"));
        return o;
    }

    static final class Bad extends Exception {
        Bad(String msg) { super(msg); }
    }

    /**
     * Saves the settings from a parsed backup, all together. A value that is missing or not valid keeps what is on the device.
     * @return a note for the user, or "".
     */
    static String restore(final Context c, JSONObject backup) throws Bad {
        JSONObject s = backup.optJSONObject("settings");
        if (s == null) throw new Bad("settings");
        SharedPreferences.Editor e = Prefs.sp(c).edit();
        String note = "";

        // The saved sign-in is sent to this address, so a file cannot change it while signed in.
        String url = text(s, "base_url");
        if (url != null && url.matches("(?i)https?://[^\\s/]+.*")) {
            if (!Prefs.loggedIn(c)) e.putString("base_url", url.replaceAll("/+$", ""));
            else if (!Prefs.origin(url).equals(Prefs.origin(Prefs.baseUrl(c))))
                note = Prefs.tr(c, "بقي عنوان Home Assistant الحالي كما هو.", "The current Home Assistant address was kept.");
        }
        // The page gets the sign-in too: only the built-in one or one on Home Assistant itself.
        String page = text(s, "page");
        if (page != null && !page.contains(":") && !page.startsWith("//")) e.putString("page", page);

        final String oldName = Prefs.deviceName(c);
        String name = text(s, "device_name");
        if (name != null && name.length() > 0 && name.length() <= 60) e.putString("device_name", name);
        String baby = text(s, "baby_name");
        if (baby != null && baby.length() <= 60) e.putString("baby_name", baby);
        String birth = text(s, "birth");
        if (birth != null && birth.matches("(\\d{4}-\\d{1,2}-\\d{1,2})?")) e.putString("birth", birth);

        pick(e, s, "lang", Lang.CODES);
        pick(e, s, "theme", Prefs.THEMES);
        pick(e, s, "saver_style", Prefs.SAVER_STYLES);
        pick(e, s, "date_fmt", Prefs.DATE_FMTS);
        pick(e, s, "month_set", Prefs.MONTH_SETS);
        pick(e, s, "size_unit", Prefs.SIZE_UNITS);
        pick(e, s, "temp_unit", Prefs.TEMP_UNITS);
        for (String k : FLAGS) flag(e, s, k);
        for (String k : Prefs.ELEMENTS) flag(e, s, "show_" + k);
        number(e, s, "saver_min", 1, 30);
        number(e, s, "brightness", 0, 100);
        number(e, s, "volume", 0, 1);
        if (s.opt("cry_sens") instanceof Number) e.putInt("cry_sens", Math.max(1, Math.min(10, s.optInt("cry_sens"))));
        for (String k : new String[]{"night_from", "night_to"})
            if (s.opt(k) instanceof Number) e.putInt(k, Math.max(0, Math.min(1439, s.optInt(k))));
        String sound = text(s, "sound_last");
        if (sound != null && sound.matches("(gen|app|file):.{1,200}")) e.putString("sound_last", sound);
        for (String[] r : Prefs.ROLES) {
            String k = "ent_" + r[0], id = text(s, k);
            if (id == null) continue;
            if (id.length() == 0) e.remove(k);
            else if (Prefs.NONE.equals(id) || id.matches(Prefs.ENTITY_ID_RE)) e.putString(k, id);
        }
        JSONArray extras = s.optJSONArray("extras");
        if (extras != null) {
            String err = Prefs.setExtras(c, extras);   // checked first: a bad list stops the restore before anything else is saved
            if (err != null) throw new Bad(err);
        }
        e.commit();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() { applied(c.getApplicationContext(), !oldName.equals(Prefs.deviceName(c))); }
        }, 300);   // the web page gets its answer before the service may restart
        return note;
    }

    /** The panel, the speaker and Home Assistant take the restored settings at once. */
    private static void applied(Context c, boolean renamed) {
        Prefs.lang(c);
        RoomService s = RoomService.instance;
        if (renamed) RoomService.restart(c);
        else if (s != null) {
            s.publishLayout();
            s.onNumberCommand(s.brightness, Prefs.brightness(c));
            s.setVolume(Prefs.volume(c));
            s.cryConfigChanged();
            s.updateNotification();
        }
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.reloadPage();
    }

    private static String text(JSONObject s, String k) {
        Object v = s.opt(k);
        return v instanceof String ? ((String) v).trim() : null;
    }
    private static void pick(SharedPreferences.Editor e, JSONObject s, String k, String[] allowed) {
        String v = text(s, k);
        if (v != null && Prefs.index(allowed, v) >= 0) e.putString(k, v);
    }
    private static void flag(SharedPreferences.Editor e, JSONObject s, String k) {
        Object v = s.opt(k);
        if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
    }
    private static void number(SharedPreferences.Editor e, JSONObject s, String k, float min, float max) {
        Object v = s.opt(k);
        if (v instanceof Number) e.putFloat(k, Math.max(min, Math.min(max, ((Number) v).floatValue())));
    }

    // ------------------------------------------------------------------ files picked on the device (background thread)
    static void write(Context c, Uri to) throws Exception {
        byte[] b = create(c).toString(2).getBytes("UTF-8");
        OutputStream out = c.getContentResolver().openOutputStream(to);
        if (out == null) throw new java.io.IOException("no stream");
        try { out.write(b); } finally { out.close(); }
    }

    static JSONObject read(Context c, Uri from) throws Exception {
        InputStream in = c.getContentResolver().openInputStream(from);
        if (in == null) throw new java.io.IOException("no stream");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try {
            byte[] b = new byte[8192];
            int r;
            while ((r = in.read(b)) > 0 && o.size() <= MAX_BYTES) o.write(b, 0, r);
        } finally {
            in.close();
        }
        return parse(c, o.size() > MAX_BYTES ? "" : o.toString("UTF-8"));
    }

    static android.content.Intent saveIntent() {
        return new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(android.content.Intent.EXTRA_TITLE, fileName());
    }
    static android.content.Intent openIntent() {   // any type: many file apps do not know .json
        return new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*");
    }
}
