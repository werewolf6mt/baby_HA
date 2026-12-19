package com.babyroom.panel;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The sleep sounds on this phone: the ones the app makes itself (SoundGen) and the audio files in
 * its "sounds" folder (Android/data/com.babyroom.panel/files/sounds, also reachable over USB and
 * from the web settings page). Everything plays without the internet.
 */
final class Sounds {
    private Sounds() {}

    static final String GEN = "gen:", FILE = "file:", APP = "app:";
    static final String[] EXTENSIONS = {".mp3", ".ogg", ".m4a", ".aac", ".wav", ".flac"};
    static final int MAX_FILES = 40;
    static final long MAX_FILE_BYTES = 80L * 1024 * 1024;

    private static final String[] GEN_AR = {"ضجيج أبيض", "ضجيج وردي", "مكنسة كهربائية", "صوت شششش", "نبض القلب", "أمواج البحر"};
    private static final String[] GEN_EN = {"White noise", "Pink noise", "Vacuum cleaner", "Shushing", "Heartbeat", "Ocean waves"};
    private static final String[] GEN_ICONS = {"〰️", "🌸", "🧹", "💤", "💓", "🌊"};

    /** Recordings bundled in the app (assets/sounds, public domain; see sounds/LICENSES.md). */
    private static final String[] APP_FILES = {"rain.ogg", "tide.ogg", "stream.ogg"};
    private static final String[] APP_AR = {"مطر", "أمواج على الصخور", "جدول ماء"};
    private static final String[] APP_EN = {"Rain", "Waves on rocks", "Flowing stream"};
    private static final String[] APP_ICONS = {"🌧️", "🌊", "💧"};
    private static volatile boolean appReady;

    static final class Sound {
        final String key, name, icon;
        final File file;      // null for generated sounds
        final long size;
        Sound(String key, String name, String icon, File file) {
            this.key = key; this.name = name; this.icon = icon; this.file = file;
            this.size = file == null ? 0 : file.length();
        }
        boolean generated() { return file == null; }
        boolean builtIn() { return key.startsWith(APP); }
        /** An audio file the user added (can be deleted). */
        boolean userFile() { return key.startsWith(FILE); }
        String kind() { return key.substring(GEN.length()); }
    }

    static File dir(Context c) {
        File d = c.getExternalFilesDir("sounds");
        if (d == null) d = new File(c.getFilesDir(), "sounds");
        if (!d.isDirectory()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    static boolean audioName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String e : EXTENSIONS) if (n.endsWith(e)) return true;
        return false;
    }

    /** A safe file name for an upload, or null: no folders, no hidden files, a known audio extension. */
    static String cleanName(String name) {
        if (name == null) return null;
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        name = name.replaceAll("[\\x00-\\x1f<>:\"|?*]", "");
        if (name.length() == 0 || name.startsWith(".") || name.length() > 120 || !audioName(name)) return null;
        return name;
    }

    /** Copies the bundled recordings out of the APK once, so MediaPlayer can loop them from a file. */
    private static synchronized File appDir(Context c) {
        File d = new File(c.getFilesDir(), "builtin_sounds");
        if (appReady) return d;
        if (!d.isDirectory()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        for (String name : APP_FILES) {
            File f = new File(d, name);
            try {
                android.content.res.AssetFileDescriptor fd = null;
                long want = -1;
                try { fd = c.getAssets().openFd("sounds/" + name); want = fd.getLength(); }
                catch (Exception ignored) { /* compressed in the APK: length unknown */ }
                finally { if (fd != null) fd.close(); }
                if (f.isFile() && (want < 0 ? f.length() > 0 : f.length() == want)) continue;
                File tmp = new File(d, name + ".tmp");
                java.io.InputStream in = c.getAssets().open("sounds/" + name);
                java.io.OutputStream out = new java.io.FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally { in.close(); out.close(); }
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(f);
            } catch (Exception e) {
                android.util.Log.w("BabyRoomSounds", "built-in sound " + name, e);
            }
        }
        appReady = true;
        return d;
    }

    static List<Sound> list(Context c) {
        List<Sound> out = new ArrayList<>();
        for (int i = 0; i < SoundGen.KINDS.length; i++) {
            out.add(new Sound(GEN + SoundGen.KINDS[i], Prefs.tr(c, GEN_AR[i], GEN_EN[i]), GEN_ICONS[i], null));
        }
        File ad = appDir(c);
        for (int i = 0; i < APP_FILES.length; i++) {
            File f = new File(ad, APP_FILES[i]);
            if (f.isFile() && f.length() > 0) out.add(new Sound(APP + APP_FILES[i], Prefs.tr(c, APP_AR[i], APP_EN[i]), APP_ICONS[i], f));
        }
        File[] files = dir(c).listFiles();
        if (files != null) {
            Arrays.sort(files, new Comparator<File>() {
                public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
            });
            int n = 0;
            for (File f : files) {
                if (!f.isFile() || !audioName(f.getName()) || f.length() == 0) continue;
                if (++n > MAX_FILES) break;
                String base = f.getName().substring(0, f.getName().lastIndexOf('.')).replace('_', ' ').trim();
                // Home Assistant picks a sound by its name, so every name must be unique
                // (e.g. "Rain.mp3" next to the built-in "Rain", or rain.mp3 next to rain.ogg).
                String nm = base.length() == 0 ? f.getName() : base;
                if (taken(out, nm)) nm = base + " (" + f.getName().substring(f.getName().lastIndexOf('.') + 1) + ")";
                for (int k = 2; taken(out, nm); k++) nm = base + " " + k;
                out.add(new Sound(FILE + f.getName(), nm, icon(base), f));
            }
        }
        return out;
    }

    private static boolean taken(List<Sound> l, String name) {
        for (Sound s : l) if (s.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    static Sound find(Context c, String key) {
        if (key == null) return null;
        for (Sound s : list(c)) if (s.key.equals(key)) return s;
        return null;
    }

    /** By its name in any language (Home Assistant may still show another language's names). */
    static Sound byName(Context c, String name) {
        for (Sound s : list(c)) if (s.name.equals(name)) return s;
        for (int i = 0; i < GEN_AR.length; i++) {
            if (Lang.same(c, name, GEN_AR[i], GEN_EN[i])) return find(c, GEN + SoundGen.KINDS[i]);
        }
        for (int i = 0; i < APP_AR.length; i++) {
            if (Lang.same(c, name, APP_AR[i], APP_EN[i])) return find(c, APP + APP_FILES[i]);
        }
        // automations made before the vacuum cleaner took the brown noise's place
        if ("ضجيج بني".equals(name) || "Brown noise".equals(name)) return find(c, GEN + "vacuum");
        return null;
    }

    /** Names for the Home Assistant select (unique, in list order). */
    static String[] names(Context c) {
        List<Sound> l = list(c);
        String[] a = new String[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i).name;
        return a;
    }

    /** An emoji from words in the file name (emoji that Android 6 can show). */
    static String icon(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        String[][] map = {
                {"مطر", "🌧️"}, {"rain", "🌧️"}, {"عاصف", "⛈️"}, {"storm", "⛈️"}, {"thunder", "⛈️"},
                {"مروح", "🌀"}, {"fan", "🌀"}, {"مكيف", "🌀"},
                {"بحر", "🌊"}, {"موج", "🌊"}, {"ocean", "🌊"}, {"sea", "🌊"}, {"wave", "🌊"},
                {"نهر", "💧"}, {"ماء", "💧"}, {"water", "💧"}, {"stream", "💧"}, {"river", "💧"},
                {"قرآن", "📖"}, {"قران", "📖"}, {"سورة", "📖"}, {"quran", "📖"}, {"surah", "📖"},
                {"تهويد", "🎶"}, {"lullaby", "🎶"}, {"brahms", "🎶"}, {"موسيق", "🎶"}, {"music", "🎶"},
                {"صندوق", "🎵"}, {"music box", "🎵"}, {"musicbox", "🎵"},
                {"طيور", "🐦"}, {"عصفور", "🐦"}, {"bird", "🐦"}, {"غاب", "🌳"}, {"forest", "🌳"},
                {"نار", "🔥"}, {"fire", "🔥"}, {"قلب", "💓"}, {"heart", "💓"}, {"رحم", "💗"}, {"womb", "💗"},
                {"شش", "💤"}, {"shush", "💤"}, {"ضجيج", "〰️"}, {"noise", "〰️"}, {"صراصير", "🍃"}, {"cricket", "🍃"},
        };
        for (String[] m : map) if (n.contains(m[0])) return m[1];
        return "🎵";
    }

    static JSONArray json(Context c) throws Exception {
        JSONArray a = new JSONArray();
        for (Sound s : list(c)) {
            a.put(new JSONObject().put("key", s.key).put("name", s.name).put("icon", s.icon)
                    .put("file", s.userFile()).put("builtin", s.builtIn()).put("size", s.size));
        }
        return a;
    }
}
