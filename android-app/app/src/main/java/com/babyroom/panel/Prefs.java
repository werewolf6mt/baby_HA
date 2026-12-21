package com.babyroom.panel;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URL;
import java.util.Locale;

/** App settings and the Home Assistant login stored on this phone only. */
final class Prefs {
    private Prefs() {}

    static final String DEFAULT_URL = "http://homeassistant.local:8123";
    /** Empty page = the panel built into the app (assets/panel.html). */
    static final String DEFAULT_PAGE = "";
    static final String OLD_PAGE = "/local/babyroom/panel.html";
    static final String DEFAULT_NAME = "Baby Room";
    static final int API_PORT = 6053;

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("babyroom", Context.MODE_PRIVATE);
    }

    static String baseUrl(Context c) { return sp(c).getString("base_url", DEFAULT_URL); }
    static String page(Context c) { return sp(c).getString("page", DEFAULT_PAGE); }
    static String deviceName(Context c) { return sp(c).getString("device_name", DEFAULT_NAME); }
    static String auth(Context c) { return sp(c).getString("auth", ""); }
    static boolean loggedIn(Context c) { return auth(c).length() > 0; }

    static void saveSettings(Context c, String baseUrl, String page, String name) {
        sp(c).edit().putString("base_url", baseUrl).putString("page", page).putString("device_name", name).apply();
    }

    static void setAuth(Context c, String json) { sp(c).edit().putString("auth", json == null ? "" : json).apply(); }

    static float brightness(Context c) { return sp(c).getFloat("brightness", 30f); }
    static void setBrightness(Context c, float v) { sp(c).edit().putFloat("brightness", v).apply(); }
    static boolean night(Context c) { return sp(c).getBoolean("night", false); }
    static void setNight(Context c, boolean v) { sp(c).edit().putBoolean("night", v).apply(); }
    /** Night mode by the clock (off until turned on). Times are minutes after midnight. */
    static boolean nightAuto(Context c) { return sp(c).getBoolean("night_auto", false); }
    static int nightFrom(Context c) { return sp(c).getInt("night_from", 19 * 60 + 30); }
    static int nightTo(Context c) { return sp(c).getInt("night_to", 7 * 60); }
    static boolean within(int m, int from, int to) { return from < to ? m >= from && m < to : from > to && (m >= from || m < to); }
    static float volume(Context c) { return sp(c).getFloat("volume", 0.3f); }
    static void setVolume(Context c, float v) { sp(c).edit().putFloat("volume", v).apply(); }

    /** The last sleep sound played (a Sounds key); the play button and the timer start it again. */
    static String lastSound(Context c) {
        String k = sp(c).getString("sound_last", Sounds.GEN + "white");
        return k.equals(Sounds.GEN + "brown") ? Sounds.GEN + "vacuum" : k;   // the vacuum cleaner took its place
    }
    static void setLastSound(Context c, String key) { sp(c).edit().putString("sound_last", key).apply(); }

    /** Options of the "Sleep Timer" select in Home Assistant; minutes in TIMER_MINUTES. */
    static final String[] TIMER_OPTIONS = {"Off", "15 min", "30 min", "45 min", "60 min", "90 min", "120 min"};
    static final int[] TIMER_MINUTES = {0, 15, 30, 45, 60, 90, 120};

    // ------------------------------------------------------------------ what the panel shows
    /** Panel elements (ids match "el-<key>" in panel.html) and their Arabic labels. */
    static final String[] ELEMENTS = {"clock", "hero", "comfort", "temp", "hum", "light", "sounds", "growth", "extras", "care", "vaccines", "measure"};
    static final String[] ELEMENT_NAMES_AR = {"الساعة والتاريخ", "بطاقة الطفل (العمر)", "راحة الغرفة", "الحرارة",
            "الرطوبة", "ضوء الغرفة", "أصوات النوم", "نمو الطفل", "كيانات إضافية", "الرضاعة والحفاض", "اللقاحات", "الوزن والطول"};
    static final String[] ELEMENT_NAMES_EN = {"Show Clock", "Show Baby Card", "Show Room Comfort", "Show Temperature",
            "Show Humidity", "Show Light", "Show Sleep Sounds", "Show Baby Growth", "Show Extra Entities", "Show Feeding & Diapers", "Show Vaccines", "Show Weight & Height"};

    static boolean shown(Context c, String key) { return sp(c).getBoolean("show_" + key, true); }
    static void setShown(Context c, String key, boolean v) { sp(c).edit().putBoolean("show_" + key, v).apply(); }

    static boolean saver(Context c) { return sp(c).getBoolean("saver", true); }
    static void setSaver(Context c, boolean v) { sp(c).edit().putBoolean("saver", v).apply(); }
    static float saverMinutes(Context c) { return sp(c).getFloat("saver_min", 2f); }
    static void setSaverMinutes(Context c, float v) { sp(c).edit().putFloat("saver_min", v).apply(); }
    static boolean wakeOnPickup(Context c) { return sp(c).getBoolean("pickup", true); }
    static void setWakeOnPickup(Context c, boolean v) { sp(c).edit().putBoolean("pickup", v).apply(); }

    // ------------------------------------------------------------------ cry detector (off until the user turns it on)
    static boolean cryOn(Context c) { return sp(c).getBoolean("cry_on", false); }
    static void setCryOn(Context c, boolean v) { sp(c).edit().putBoolean("cry_on", v).apply(); }
    static int crySensitivity(Context c) { return sp(c).getInt("cry_sens", 5); }
    static void setCrySensitivity(Context c, int v) { sp(c).edit().putInt("cry_sens", Math.max(1, Math.min(10, v))).apply(); }
    static boolean autoSoothe(Context c) { return sp(c).getBoolean("cry_soothe", false); }
    static void setAutoSoothe(Context c, boolean v) { sp(c).edit().putBoolean("cry_soothe", v).apply(); }

    // ------------------------------------------------------------------ language
    /** A code from Lang.CODES. The first default follows the phone's language. */
    static String lang(Context c) {
        String v = sp(c).getString("lang", null);
        if (v == null) v = java.util.Locale.getDefault().getLanguage();
        if (index(Lang.CODES, v) < 0) v = "en";
        Lang.use(c, v);
        return v;
    }
    static void setLang(Context c, String v) {
        if (index(Lang.CODES, v) < 0) return;
        sp(c).edit().putString("lang", v).apply();
        Lang.use(c, v);
    }
    /** For code without a Context (HaAuth messages): the last language read. */
    static String trs(String ar, String en) { return Lang.arabic() ? ar : Lang.text(en); }
    /** Right to left. */
    static boolean rtl(Context c) { return "ar".equals(lang(c)); }
    /** Picks the text for the app's language: Arabic, English, or the English text's translation. */
    static String tr(Context c, String ar, String en) { return rtl(c) ? ar : Lang.text(en); }
    static String[] tr(Context c, String[] ar, String[] en) {
        String[] out = new String[en.length];
        for (int i = 0; i < out.length; i++) out[i] = tr(c, ar[i], en[i]);
        return out;
    }

    // ------------------------------------------------------------------ theme
    static final String[] THEMES = {"pink", "blue", "mint", "peach", "dark", "lavender", "lemon", "ocean", "sand", "navy", "forest"};
    static final String[] THEME_NAMES_AR = {"وردي", "أزرق سماوي", "نعناعي", "مشمشي", "ليلي داكن",
            "لافندر", "ليموني", "بحري", "رملي", "أزرق داكن", "أخضر داكن"};
    /** Also the option names of the Home Assistant select. */
    static final String[] THEME_NAMES_EN = {"Pink", "Sky Blue", "Mint", "Peach", "Dark",
            "Lavender", "Lemon", "Ocean", "Sand", "Dark Blue", "Dark Green"};
    /** Background, ink and title colours of the native screens, per theme. */
    private static final int[][] THEME_COLORS = {
            {0xFFFFEDF4, 0xFF5E2340, 0xFFA81E58, 0xFF8A3F63},
            {0xFFEEF7FF, 0xFF24466B, 0xFF1D3F73, 0xFF4C6A8C},
            {0xFFEEFBF5, 0xFF1F5A48, 0xFF17644D, 0xFF3F7564},
            {0xFFFFF4EA, 0xFF6B3B22, 0xFF8A3F14, 0xFF8A5A3F},
            {0xFF1B1530, 0xFFE9E0FF, 0xFFF3D7FF, 0xFFB9A9D9},
            {0xFFF6F2FF, 0xFF47356B, 0xFF3B2670, 0xFF6A5890},
            {0xFFFFFBEA, 0xFF5C4A14, 0xFF6B4E00, 0xFF77622C},
            {0xFFEBFAFB, 0xFF0F4C5C, 0xFF0B4453, 0xFF3A6C7A},
            {0xFFFBF7F1, 0xFF574738, 0xFF4A392A, 0xFF746251},
            {0xFF152030, 0xFFE5EDFA, 0xFFDDE8F9, 0xFFA9BCD9},
            {0xFF153026, 0xFFE5FAF2, 0xFFDDF9EF, 0xFFA9D9C7},
    };
    static String theme(Context c) { return sp(c).getString("theme", "pink"); }
    static void setTheme(Context c, String v) { if (index(THEMES, v) >= 0) sp(c).edit().putString("theme", v).apply(); }
    static int themeIndex(Context c) { return Math.max(0, index(THEMES, theme(c))); }
    static String themeName(Context c, int i) { return tr(c, THEME_NAMES_AR[i], THEME_NAMES_EN[i]); }
    /** 0 background, 1 ink, 2 title, 3 muted. */
    static int color(Context c, int which) { return THEME_COLORS[themeIndex(c)][which]; }
    static int index(String[] a, String v) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(v)) return i;
        return -1;
    }

    // ------------------------------------------------------------------ ESPHome encryption
    /** On by default, with a key made on the phone the first time it is needed. */
    static boolean encryption(Context c) { return sp(c).getBoolean("api_enc", true); }
    static void setEncryption(Context c, boolean v) { sp(c).edit().putBoolean("api_enc", v).apply(); }
    static String apiKey(Context c) {
        String k = sp(c).getString("api_key", "");
        if (com.babyroom.panel.esphome.Noise.decodeKey(k) == null) {
            k = com.babyroom.panel.esphome.Noise.newKeyBase64();
            sp(c).edit().putString("api_key", k).apply();
        }
        return k;
    }
    static void setApiKey(Context c, String k) { sp(c).edit().putString("api_key", k).apply(); }

    // ------------------------------------------------------------------ web settings page
    static final int WEB_PORT = 8080;
    static boolean webEnabled(Context c) { return sp(c).getBoolean("web_on", true); }
    static void setWebEnabled(Context c, boolean v) { sp(c).edit().putBoolean("web_on", v).apply(); }

    // ------------------------------------------------------------------ screensaver style
    static final String[] SAVER_STYLES = {"baby", "night", "clock", "balloons", "photo", "random"};
    static final String[] SAVER_NAMES_AR = {"وجه طفل متحرك", "سماء الليل", "ساعة كبيرة", "بالونات", "صورة الطفل", "عشوائي (يتغير كل مرة)"};
    /** Also the option names of the Home Assistant select. */
    static final String[] SAVER_NAMES_EN = {"Baby Face", "Night Sky", "Big Clock", "Balloons", "Baby Photo", "Random"};
    static String saverStyle(Context c) { return sp(c).getString("saver_style", "baby"); }

    // ------------------------------------------------------------------ the date on the panel
    static final String[] DATE_FMTS = {"full", "long", "short", "num", "iso"};
    static final String[] DATE_NAMES_AR = {"الجمعة 18 ديسمبر 2026", "الجمعة 18 ديسمبر", "18 ديسمبر", "18/12/2026", "2026-12-18"};
    static final String[] DATE_NAMES_EN = {"Friday, December 18, 2026", "Friday, December 18", "December 18", "18/12/2026", "2026-12-18"};
    /** Arabic month names: Egypt and the Gulf, the Levant and Iraq, the Maghreb. */
    static final String[] MONTH_SETS = {"std", "levant", "maghreb"};
    static final String[] MONTH_NAMES_AR = {"يناير، فبراير، مارس…", "كانون الثاني، شباط، آذار…", "جانفي، فيفري، مارس…"};
    static final String[] MONTH_NAMES_EN = {"Yanayir, Fibrayir… (Egypt, Gulf)", "Kanun al-Thani, Shubat… (Levant, Iraq)", "Janfi, Fifri… (Maghreb)"};
    /** Reads and writes one string setting (for the settings screen's pickers). */
    interface Getter { String get(); void set(String v); }
    static String dateFmt(Context c) { return sp(c).getString("date_fmt", "long"); }
    static void setDateFmt(Context c, String v) { if (index(DATE_FMTS, v) >= 0) sp(c).edit().putString("date_fmt", v).apply(); }
    static String monthSet(Context c) { return sp(c).getString("month_set", "std"); }
    static void setMonthSet(Context c, String v) { if (index(MONTH_SETS, v) >= 0) sp(c).edit().putString("month_set", v).apply(); }
    static boolean hijri(Context c) { return sp(c).getBoolean("hijri", true); }
    static void setHijri(Context c, boolean v) { sp(c).edit().putBoolean("hijri", v).apply(); }
    /** Weight and height: kilograms and centimeters, or pounds, ounces and inches. What is saved in Home Assistant stays kg and cm. */
    static final String[] SIZE_UNITS = {"metric", "us"};
    static final String[] SIZE_NAMES_AR = {"كيلوغرام، سنتيمتر", "رطل وأونصة، بوصة"};
    static final String[] SIZE_NAMES_EN = {"Kilograms, centimeters", "Pounds and ounces, inches"};
    static final String[] TEMP_UNITS = {"auto", "c", "f"};
    static final String[] TEMP_NAMES_AR = {"كما يرسلها الحساس", "مئوية °C", "فهرنهايت °F"};
    static final String[] TEMP_NAMES_EN = {"As the sensor sends it", "Celsius °C", "Fahrenheit °F"};
    /** Until one is picked: pounds and inches on a device set to the United States, kilograms elsewhere. */
    static String sizeUnit(Context c) {
        return sp(c).getString("size_unit", "US".equals(java.util.Locale.getDefault().getCountry()) ? "us" : "metric");
    }
    static void setSizeUnit(Context c, String v) { if (index(SIZE_UNITS, v) >= 0) sp(c).edit().putString("size_unit", v).apply(); }
    static String tempUnit(Context c) { return sp(c).getString("temp_unit", "auto"); }
    static void setTempUnit(Context c, String v) { if (index(TEMP_UNITS, v) >= 0) sp(c).edit().putString("temp_unit", v).apply(); }
    static void setSaverStyle(Context c, String v) { sp(c).edit().putString("saver_style", v).apply(); }
    static int saverIndex(String style) {
        for (int i = 0; i < SAVER_STYLES.length; i++) if (SAVER_STYLES[i].equals(style)) return i;
        return 0;
    }
    static String saverName(Context c, int i) { return tr(c, SAVER_NAMES_AR[i], SAVER_NAMES_EN[i]); }
    static String elementName(Context c, int i) {
        return tr(c, ELEMENT_NAMES_AR[i], ELEMENT_NAMES_EN[i].replaceFirst("^Show ", ""));
    }

    /** {"show":{...},"screensaver":{"enabled":true,"minutes":2,"style":"baby"}} — read by roomApplyLayout() in panel.html. */
    static String layoutJson(Context c) {
        StringBuilder sb = new StringBuilder("{\"show\":{");
        for (int i = 0; i < ELEMENTS.length; i++) {
            sb.append(i == 0 ? "" : ",").append('"').append(ELEMENTS[i]).append("\":").append(shown(c, ELEMENTS[i]));
        }
        sb.append("},\"theme\":\"").append(theme(c)).append("\",\"screensaver\":{\"enabled\":").append(saver(c)).append(",\"minutes\":")
                .append(saverMinutes(c)).append(",\"style\":\"").append(saverStyle(c)).append("\"}")
                .append(",\"date\":{\"fmt\":\"").append(dateFmt(c)).append("\",\"months\":\"").append(monthSet(c))
                .append("\",\"hijri\":").append(hijri(c))
                .append("},\"units\":{\"size\":\"").append(sizeUnit(c)).append("\",\"temp\":\"").append(tempUnit(c)).append("\"}}");
        sb.insert(sb.length() - 1, ",\"photo\":" + BabyPhoto.version(c));
        return sb.toString();
    }

    // ------------------------------------------------------------------ what the panel shows (entity ids)
    /** Panel roles: key, Arabic label, domain filter, device_class filter (or ""), default id. */
    static final String[][] ROLES = {
            {"temp", "حساس الحرارة (اختياري)", "sensor", "temperature", ""},
            {"hum", "حساس الرطوبة (اختياري)", "sensor", "humidity", ""},
            {"light", "ضوء غرفة طفلي", "light", "", ""},
            {"speaker", "السماعة (هذا الهاتف)", "media_player", "", ""},
            {"co2", "حساس ثاني أكسيد الكربون (اختياري)", "sensor", "carbon_dioxide", ""},
            {"noise", "حساس الضجيج (اختياري)", "sensor", "sound_pressure", ""},
            {"lux", "حساس الإضاءة (اختياري)", "sensor", "illuminance", ""},
    };
    static final String[] ROLE_NAMES_EN = {"Temperature sensor (optional)", "Humidity sensor (optional)", "Baby's room light", "Speaker (this phone)",
            "CO₂ sensor (optional)", "Noise sensor (optional)", "Light level sensor (optional)"};
    /** Roles that can be left empty: the panel then hides that card. */
    static boolean optionalRole(String key) {
        return "light".equals(key) || "temp".equals(key) || "hum".equals(key) || "co2".equals(key) || "noise".equals(key) || "lux".equals(key);
    }
    /** Saved for a sensor the user has not got: an empty id would mean "the default entity" to the panel. */
    static final String NONE = "none";
    static String roleName(Context c, int i) { return tr(c, ROLES[i][1], ROLE_NAMES_EN[i]); }

    static String entity(Context c, String role) {
        String def = "";
        for (String[] r : ROLES) if (r[0].equals(role)) def = r[4];
        if ("speaker".equals(role)) def = "media_player." + slug(deviceName(c)).replace('-', '_') + "_speaker";
        return sp(c).getString("ent_" + role, def);
    }
    static void setEntity(Context c, String role, String id) { sp(c).edit().putString("ent_" + role, id).apply(); }

    // ------------------------------------------------------------------ extra entities (added by hand)
    static final int MAX_EXTRAS = 8;
    static final String ENTITY_ID_RE = "[a-z_]+\\.[a-z0-9_]+";

    /** [{"id":"switch.fan","name":"Fan"}, …] — shown in the panel's "extras" card; name may be "". */
    static org.json.JSONArray extras(Context c) {
        try { return new org.json.JSONArray(sp(c).getString("extras", "[]")); }
        catch (Exception e) { return new org.json.JSONArray(); }
    }

    /** Checks and saves the list. @return an error message, or null. */
    static String setExtras(Context c, org.json.JSONArray in) {
        try {
            org.json.JSONArray out = new org.json.JSONArray();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < in.length(); i++) {
                org.json.JSONObject e = in.getJSONObject(i);
                String id = e.optString("id", "").trim().toLowerCase(Locale.ROOT);
                if (id.length() == 0 || !seen.add(id)) continue;
                if (!id.matches(ENTITY_ID_RE)) return trs("معرّف غير صحيح: ", "Not a valid entity id: ") + id;
                String name = e.optString("name", "").trim();
                if (name.length() > 40) name = name.substring(0, 40);
                out.put(new org.json.JSONObject().put("id", id).put("name", name));
            }
            if (out.length() > MAX_EXTRAS) return trs("الحد الأقصى " + MAX_EXTRAS + " كيانات", "At most " + MAX_EXTRAS + " entities");
            sp(c).edit().putString("extras", out.toString()).apply();
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }

    /** The name on the baby card; empty shows "طفلي" / "My baby". */
    static String babyName(Context c) {
        String n = sp(c).getString("baby_name", "").trim();
        return n.length() == 0 ? tr(c, "طفلي", "My baby") : n;
    }
    static String birth(Context c) { return sp(c).getString("birth", ""); }
    static void setBaby(Context c, String name, String birth) {
        sp(c).edit().putString("baby_name", name).putString("birth", birth).apply();
    }

    /** {"temp":..,"hum":..,"light":..,"speaker":..,"babyName":..,"birth":..} — merged into CONFIG in panel.html. */
    static String configJson(Context c) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            for (String[] r : ROLES) o.put(r[0], entity(c, r[0]));
            o.put("babyName", babyName(c));
            o.put("birth", birth(c));
            o.put("lang", lang(c));
            o.put("extras", extras(c));
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    static boolean builtInPage(Context c) {
        String p = page(c).trim();
        return p.length() == 0 || p.equals(OLD_PAGE);
    }

    /** The first-run wizard was finished. */
    static boolean setupDone(Context c) { return sp(c).getBoolean("setup_done", false); }
    static void setSetupDone(Context c, boolean v) { sp(c).edit().putBoolean("setup_done", v).apply(); }
    static boolean ready(Context c) { return loggedIn(c) && setupDone(c); }

    // ------------------------------------------------------------------ kiosk (device owner)
    static boolean kiosk(Context c) { return sp(c).getBoolean("kiosk", true); }
    static void setKiosk(Context c, boolean v) { sp(c).edit().putBoolean("kiosk", v).apply(); }
    static String pinHash(Context c) { return sp(c).getString("pin", ""); }
    static void setPinHash(Context c, String h) { sp(c).edit().putString("pin", h).apply(); }
    /** The app password (stored as "pin"): chosen by the user, at least this long. */
    static final int MIN_PASSWORD = 4;
    static boolean hasPassword(Context c) { return pinHash(c).length() > 0; }
    /** Home Assistant turned the lock switch off (the way back in after a forgotten password): the settings open once without it. */
    static boolean pinBypass(Context c) { return sp(c).getBoolean("pin_bypass", false); }
    static void setPinBypass(Context c, boolean v) { sp(c).edit().putBoolean("pin_bypass", v).apply(); }
    static long tempUnlockUntil(Context c) { return sp(c).getLong("unlock_until", 0); }
    static void setTempUnlockUntil(Context c, long t) { sp(c).edit().putLong("unlock_until", t).apply(); }

    static String storedMac(Context c) { return sp(c).getString("mac", ""); }
    static void setStoredMac(Context c, String mac) { sp(c).edit().putString("mac", mac).apply(); }

    /** "http://homeassistant.local:8123/" — the same value the panel page uses as its OAuth client_id. */
    static String origin(String baseUrl) {
        try {
            URL u = new URL(baseUrl.trim());
            int port = u.getPort();
            return u.getProtocol() + "://" + u.getHost() + (port == -1 ? "" : ":" + port) + "/";
        } catch (Exception e) {
            return baseUrl;
        }
    }

    static String pageUrl(Context c) {
        String o = origin(baseUrl(c));
        String p = builtInPage(c) ? OLD_PAGE : page(c);
        if (p.startsWith("http://") || p.startsWith("https://")) return p;
        return o + (p.startsWith("/") ? p.substring(1) : p);
    }

    /** "Baby Room" -> "baby-room" (the ESPHome node name; keep it stable once added to HA). */
    static String slug(String name) {
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 31) s = s.substring(0, 31).replaceAll("-+$", "");
        return s.length() == 0 ? "baby-room" : s;
    }
}
