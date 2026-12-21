package com.babyroom.panel;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;

import com.babyroom.panel.esphome.Noise;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Locale;

/**
 * Settings as JSON for the web settings page: read them all, or apply a change.
 * Changes go through the same paths as Home Assistant's commands, so the panel and HA update at once.
 */
final class AppSettings {
    private AppSettings() {}

    static JSONObject state(Context c) throws Exception {
        JSONObject o = new JSONObject();
        RoomService s = RoomService.instance;
        o.put("version", BuildConfig.VERSION_NAME);
        o.put("deviceName", Prefs.deviceName(c));
        o.put("slug", Prefs.slug(Prefs.deviceName(c)));
        o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
        o.put("ip", wifiIp(c));
        o.put("espPort", s == null || s.port == 0 ? Prefs.API_PORT : s.port);
        o.put("clients", s == null ? 0 : s.clientCount());
        o.put("battery", battery(c));
        o.put("lang", Prefs.lang(c));
        o.put("theme", Prefs.theme(c));
        o.put("themes", list(c, Prefs.THEMES, Prefs.THEME_NAMES_AR, Prefs.THEME_NAMES_EN));
        o.put("saver", Prefs.saver(c));
        o.put("saverMinutes", Math.round(Prefs.saverMinutes(c)));
        o.put("saverStyle", Prefs.saverStyle(c));
        o.put("styles", list(c, Prefs.SAVER_STYLES, Prefs.SAVER_NAMES_AR, Prefs.SAVER_NAMES_EN));
        o.put("pickup", Prefs.wakeOnPickup(c));
        o.put("dateFmt", Prefs.dateFmt(c));
        o.put("dateFmts", list(c, Prefs.DATE_FMTS, Prefs.DATE_NAMES_AR, Prefs.DATE_NAMES_EN));
        o.put("monthSet", Prefs.monthSet(c));
        o.put("monthSets", list(c, Prefs.MONTH_SETS, Prefs.MONTH_NAMES_AR, Prefs.MONTH_NAMES_EN));
        o.put("hijri", Prefs.hijri(c));
        o.put("sizeUnit", Prefs.sizeUnit(c));
        o.put("sizeUnits", list(c, Prefs.SIZE_UNITS, Prefs.SIZE_NAMES_AR, Prefs.SIZE_NAMES_EN));
        o.put("tempUnit", Prefs.tempUnit(c));
        o.put("tempUnits", list(c, Prefs.TEMP_UNITS, Prefs.TEMP_NAMES_AR, Prefs.TEMP_NAMES_EN));
        RoomService rs = RoomService.instance;
        if (rs != null) o.put("cry", rs.cryState());
        o.put("night", Prefs.night(c));
        o.put("brightness", Math.round(Prefs.brightness(c)));
        JSONArray els = new JSONArray();
        for (int i = 0; i < Prefs.ELEMENTS.length; i++) {
            els.put(new JSONObject().put("key", Prefs.ELEMENTS[i]).put("name", Prefs.elementName(c, i))
                    .put("on", Prefs.shown(c, Prefs.ELEMENTS[i])));
        }
        o.put("elements", els);
        JSONArray roles = new JSONArray();
        for (int i = 0; i < Prefs.ROLES.length; i++) {
            roles.put(new JSONObject().put("key", Prefs.ROLES[i][0]).put("name", Prefs.roleName(c, i))
                    .put("id", Prefs.entity(c, Prefs.ROLES[i][0])));
        }
        o.put("roles", roles);
        o.put("extras", Prefs.extras(c));
        o.put("maxExtras", Prefs.MAX_EXTRAS);
        o.put("babyName", Prefs.babyName(c));
        o.put("birth", Prefs.birth(c));
        o.put("photo", BabyPhoto.version(c));
        o.put("encryption", Prefs.encryption(c));
        o.put("key", Prefs.apiKey(c));
        o.put("loggedIn", Prefs.loggedIn(c));
        o.put("haUrl", Prefs.baseUrl(c));
        o.put("kiosk", Kiosk.active(c));
        return o;
    }

    private static JSONArray list(Context c, String[] keys, String[] ar, String[] en) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < keys.length; i++) a.put(new JSONObject().put("key", keys[i]).put("name", Prefs.tr(c, ar[i], en[i])));
        return a;
    }

    /** The panel shows the date as just set. */
    private static void dateChanged() {
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.applyLayout();
    }

    /** Applies the given settings. @return an error message, or null. */
    static String apply(Context c, JSONObject ch) throws Exception {
        RoomService s = RoomService.instance;
        if (s == null) return Prefs.tr(c, "خدمة التطبيق متوقفة", "The app service is stopped");
        Iterator<String> it = ch.keys();
        while (it.hasNext()) {
            String k = it.next();
            switch (k) {
                case "lang": {
                    int i = Prefs.index(Lang.CODES, ch.getString(k));
                    if (i < 0) return "bad language";
                    s.onSelectCommand(s.language, Lang.NAMES[i]);
                    break;
                }
                case "theme": {
                    int i = Prefs.index(Prefs.THEMES, ch.getString(k));
                    if (i < 0) return "bad theme";
                    s.onSelectCommand(s.themeSel, Prefs.THEME_NAMES_EN[i]);
                    break;
                }
                case "saverStyle": {
                    int i = Prefs.index(Prefs.SAVER_STYLES, ch.getString(k));
                    if (i < 0) return "bad style";
                    s.onSelectCommand(s.saverStyle, Prefs.SAVER_NAMES_EN[i]);
                    break;
                }
                case "saver": s.onSwitchCommand(s.saver, ch.getBoolean(k)); break;
                case "dateFmt": Prefs.setDateFmt(c, ch.getString(k)); dateChanged(); break;
                case "monthSet": Prefs.setMonthSet(c, ch.getString(k)); dateChanged(); break;
                case "hijri": Prefs.setHijri(c, ch.getBoolean(k)); dateChanged(); break;
                case "sizeUnit": Prefs.setSizeUnit(c, ch.getString(k)); dateChanged(); break;
                case "tempUnit": Prefs.setTempUnit(c, ch.getString(k)); dateChanged(); break;
                case "pickup": s.onSwitchCommand(s.pickup, ch.getBoolean(k)); break;
                case "cry": {
                    JSONObject cr = ch.getJSONObject(k);
                    if (cr.has("on")) Prefs.setCryOn(c, cr.getBoolean("on"));
                    if (cr.has("sensitivity")) Prefs.setCrySensitivity(c, cr.getInt("sensitivity"));
                    if (cr.has("soothe")) Prefs.setAutoSoothe(c, cr.getBoolean("soothe"));
                    s.cryConfigChanged();
                    break;
                }
                case "night": s.onSwitchCommand(s.night, ch.getBoolean(k)); break;
                case "saverMinutes": s.onNumberCommand(s.saverMinutes, (float) ch.getDouble(k)); break;
                case "brightness": s.onNumberCommand(s.brightness, (float) ch.getDouble(k)); break;
                case "show": {
                    JSONObject sh = ch.getJSONObject(k);
                    for (int i = 0; i < Prefs.ELEMENTS.length; i++) {
                        if (sh.has(Prefs.ELEMENTS[i])) s.onSwitchCommand(s.show[i], sh.getBoolean(Prefs.ELEMENTS[i]));
                    }
                    break;
                }
                case "ent": {
                    JSONObject en = ch.getJSONObject(k);
                    for (String[] r : Prefs.ROLES) {
                        if (!en.has(r[0])) continue;
                        String id = en.getString(r[0]).trim();
                        if (id.length() > 0 && !Prefs.NONE.equals(id) && !id.matches("[a-z_]+\\.[a-z0-9_]+")) return Prefs.tr(c, "معرّف غير صحيح: ", "Not a valid entity id: ") + id;
                        Prefs.setEntity(c, r[0], id);
                    }
                    reloadPanel();
                    break;
                }
                case "extras": {
                    String err = Prefs.setExtras(c, ch.getJSONArray(k));
                    if (err != null) return err;
                    reloadPanel();
                    s.publishLayout();
                    break;
                }
                case "baby": {
                    JSONObject b = ch.getJSONObject(k);
                    String name = b.optString("name", "").trim(), birth = b.optString("birth", "").trim();
                    if (birth.length() > 0 && !birth.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) return Prefs.tr(c, "تاريخ الميلاد غير صحيح", "The birth date is not valid");
                    Prefs.setBaby(c, name, birth);
                    reloadPanel();
                    break;
                }
                case "encryption": {
                    Prefs.setEncryption(c, ch.getBoolean(k));
                    applyEncryption(s);
                    break;
                }
                case "newKey": {
                    Prefs.setApiKey(c, Noise.newKeyBase64());
                    Prefs.setEncryption(c, true);
                    applyEncryption(s);
                    break;
                }
                case "action": {
                    String a = ch.getString(k);
                    if ("showSaver".equals(a)) s.onButtonPress(s.saverPreview);
                    else if ("reload".equals(a)) s.onButtonPress(s.reload);
                    break;
                }
                default:
                    return "unknown setting: " + k;
            }
        }
        return null;
    }

    private static void applyEncryption(final RoomService s) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            public void run() { s.applyEncryption(); }
        });
    }

    private static void reloadPanel() {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                RoomService.Ui u = RoomService.ui;
                if (u != null) u.reloadPage();
            }
        });
    }

    private static int battery(Context c) {
        if (Build.VERSION.SDK_INT >= 21) {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        }
        return -1;
    }

    @SuppressWarnings("deprecation")
    static String wifiIp(Context c) {
        return Compat.localIp(c);
    }
}
