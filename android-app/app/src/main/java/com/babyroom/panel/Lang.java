package com.babyroom.panel;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * The app's languages. Arabic and English are written in the code (Prefs.tr); the others are
 * translations of the English texts in assets/lang.js, the same file the pages use.
 * A text without a translation shows in English.
 */
final class Lang {
    private Lang() {}

    static final String[] CODES = {"ar", "en", "tr", "de", "fr", "es"};
    /** In the same order; also the options of the Home Assistant select. */
    static final String[] NAMES = {"العربية", "English", "Türkçe", "Deutsch", "Français", "Español"};

    private static volatile String code = "ar";
    private static volatile JSONObject all;       // {"tr":{"English text":"translation",…},…}

    static boolean arabic() { return "ar".equals(code); }

    static void use(Context c, String v) {
        if (all == null && !"ar".equals(v) && !"en".equals(v)) load(c);
        code = v;
    }

    /** The English text in the app's language. */
    static String text(String en) { return text(code, en); }

    static String text(String lang, String en) {
        JSONObject a = all, d = a == null ? null : a.optJSONObject(lang);
        return d == null ? en : d.optString(en, en);
    }

    /** Is this name that text, in any of the languages? (Home Assistant may still show an older language's names.) */
    static boolean same(Context c, String name, String ar, String en) {
        if (name.equals(ar) || name.equals(en)) return true;
        load(c);
        for (String l : CODES) if (name.equals(text(l, en))) return true;
        return false;
    }

    static String page(Context c) throws java.io.IOException {
        InputStream in = c.getAssets().open("lang.js");
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static synchronized void load(Context c) {
        if (all != null) return;
        try {
            String s = page(c);
            all = new JSONObject(s.substring(s.indexOf("window.BR_LANG = ") + 17));
        } catch (Exception e) {
            Log.w("BabyRoom", "lang.js", e);
            all = new JSONObject();
        }
    }
}
