package com.babyroom.panel;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Web settings page: http://<phone>:8080 on the home network.
 * Signing in needs the app password the user chose on the phone; the page then sends
 * a session token in a header (not a cookie, so other web sites cannot act for the user).
 */
final class WebSettingsServer {
    private static final String TAG = "BabyRoom";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final long SESSION_MS = 12L * 3600 * 1000;
    private static final int MAX_BODY = 64 * 1024;

    private final Context ctx;
    private volatile ServerSocket ss;
    private volatile boolean running;
    volatile int port;

    private final Map<String, Long> sessions = new HashMap<String, Long>();
    private int failures;
    private long lockedUntil;
    private final SecureRandom rng = new SecureRandom();

    WebSettingsServer(Context c) { ctx = c.getApplicationContext(); }

    void start() {
        running = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                for (int p = Prefs.WEB_PORT; p < Prefs.WEB_PORT + 8 && running; p++) {
                    try {
                        ServerSocket s = new ServerSocket();
                        s.setReuseAddress(true);
                        try { s.bind(new InetSocketAddress(p)); }
                        catch (IOException e) { s.close(); continue; }
                        ss = s;
                        port = p;
                        Log.i(TAG, "web settings on port " + p);
                        acceptLoop();
                        return;
                    } catch (IOException e) {
                        Log.i(TAG, "web settings: " + e);
                    }
                }
            }
        }, "web-settings");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        port = 0;
        try { if (ss != null) ss.close(); } catch (IOException ignored) {}
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = ss.accept();
                Thread t = new Thread(new Runnable() { public void run() { serve(s); } }, "web-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) Log.i(TAG, "web accept: " + e);
            }
        }
    }

    // ------------------------------------------------------------------ HTTP
    private void serve(Socket s) {
        try {
            s.setSoTimeout(20000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] rl = line.split(" ");
            if (rl.length < 2) return;
            String method = rl[0], target = rl[1];
            Map<String, String> headers = new HashMap<String, String>();
            String h;
            while ((h = readLine(in)) != null && h.length() > 0) {
                int i = h.indexOf(':');
                if (i > 0) headers.put(h.substring(0, i).trim().toLowerCase(java.util.Locale.ROOT), h.substring(i + 1).trim());
            }
            long len = 0;
            try { len = Long.parseLong(headers.containsKey("content-length") ? headers.get("content-length") : "0"); }
            catch (NumberFormatException ignored) {}
            if ("POST".equals(method) && target.startsWith("/api/sounds/upload?")) {
                // big audio files are streamed straight to the sounds folder, never held in memory
                upload(in, out, target.substring(target.indexOf('?') + 1), headers.get("x-token"), len);
                return;
            }
            if ("POST".equals(method) && "/api/photo/upload".equals(target)) {
                uploadPhoto(in, out, headers.get("x-token"), len);
                return;
            }
            if (len < 0 || len > MAX_BODY) { send(out, 413, "text/plain", "too large".getBytes(UTF8)); return; }
            byte[] body = new byte[(int) len];
            int off = 0;
            while (off < len) {
                int r = in.read(body, off, (int) len - off);
                if (r < 0) break;
                off += r;
            }
            String path = target, query = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            route(out, method, path, query, headers.get("x-token"), new String(body, 0, off, UTF8));
        } catch (Exception e) {
            Log.i(TAG, "web: " + e);
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private void route(OutputStream out, String method, String path, String query, String token, String body) throws Exception {
        if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
            send(out, 200, "text/html; charset=utf-8", asset("web.html"));
            return;
        }
        if ("GET".equals(method) && "/lang.js".equals(path)) {
            send(out, 200, "application/javascript; charset=utf-8", asset("lang.js"));
            return;
        }
        if (!path.startsWith("/api/")) { send(out, 404, "text/plain", "not found".getBytes(UTF8)); return; }

        if ("POST".equals(method) && "/api/login".equals(path)) {
            JSONObject b = new JSONObject(body.length() == 0 ? "{}" : body);
            json(out, 200, login(b.optString("code", "")));
            return;
        }
        if (!valid(token)) { json(out, 401, new JSONObject().put("error", "login")); return; }

        if ("GET".equals(method) && "/api/state".equals(path)) {
            json(out, 200, AppSettings.state(ctx));
        } else if ("POST".equals(method) && "/api/set".equals(path)) {
            String err = AppSettings.apply(ctx, new JSONObject(body));
            Thread.sleep(300);   // let the main thread apply it before reading the state back
            JSONObject r = new JSONObject().put("state", AppSettings.state(ctx));
            if (err != null) r.put("error", err);
            json(out, 200, r);
        } else if ("GET".equals(method) && "/api/backup".equals(path)) {
            json(out, 200, new JSONObject().put("name", Backup.fileName()).put("text", Backup.create(ctx).toString(2)));
        } else if ("POST".equals(method) && "/api/restore".equals(path)) {
            JSONObject r = new JSONObject();
            try {
                r.put("note", Backup.restore(ctx, Backup.parse(ctx, body)));
            } catch (Backup.Bad e) {
                r.put("error", e.getMessage());
            }
            json(out, 200, r);
        } else if ("GET".equals(method) && "/api/entities".equals(path)) {
            String role = param(query, "role");
            try {
                List<JSONObject> list = EntityList.fetch(ctx, role);
                json(out, 200, new JSONObject().put("items", new JSONArray(list)));
            } catch (Exception e) {
                json(out, 200, new JSONObject().put("error", Prefs.tr(ctx, "تعذّر جلب القائمة من Home Assistant", "Could not get the list from Home Assistant")));
            }
        } else if ("GET".equals(method) && "/api/photo".equals(path)) {
            if (BabyPhoto.version(ctx) == 0) { send(out, 404, "text/plain", "not found".getBytes(UTF8)); return; }
            InputStream in = new java.io.FileInputStream(BabyPhoto.file(ctx));
            try { send(out, 200, BabyPhoto.type(ctx), all(in)); } finally { in.close(); }
        } else if ("POST".equals(method) && "/api/photo/delete".equals(path)) {
            BabyPhoto.remove(ctx);
            photoChanged();
            json(out, 200, new JSONObject().put("photo", 0));
        } else if ("GET".equals(method) && "/api/sounds".equals(path)) {
            json(out, 200, soundState());
        } else if ("POST".equals(method) && path.startsWith("/api/sounds/")) {
            final JSONObject b = new JSONObject(body.length() == 0 ? "{}" : body);
            final String what = path.substring("/api/sounds/".length());
            String err = null;
            if ("delete".equals(what)) {
                err = deleteSound(b.optString("key"));
            } else {
                onMain(new Runnable() {
                    public void run() {
                        RoomService s = RoomService.instance;
                        if (s == null) return;
                        if ("play".equals(what)) s.playSound(b.optString("key"));
                        else if ("stop".equals(what)) s.stopSound();
                        else if ("timer".equals(what)) s.setSleepTimer(b.optInt("minutes"));
                        else if ("volume".equals(what)) s.setVolume((float) b.optDouble("volume", 0.3));
                    }
                });
            }
            JSONObject r = soundState();
            if (err != null) r.put("error", err);
            json(out, 200, r);
        } else if ("POST".equals(method) && "/api/logout".equals(path)) {
            synchronized (sessions) { sessions.remove(token); }
            json(out, 200, new JSONObject().put("ok", true));
        } else {
            send(out, 404, "text/plain", "not found".getBytes(UTF8));
        }
    }

    private JSONObject login(String code) throws Exception {
        synchronized (sessions) {
            long now = System.currentTimeMillis();
            if (now < lockedUntil) {
                return new JSONObject().put("error", Prefs.tr(ctx, "محاولات كثيرة، انتظر دقيقة", "Too many tries; wait a minute"));
            }
            if (!Prefs.hasPassword(ctx)) {
                return new JSONObject().put("error", Prefs.tr(ctx, "اختر كلمة سر التطبيق من إعدادات الهاتف أولاً",
                        "Choose the app password in the phone's settings first"));
            }
            if (!Kiosk.checkPin(ctx, code)) {
                if (++failures >= 5) { failures = 0; lockedUntil = now + 60000; }
                return new JSONObject().put("error", Prefs.tr(ctx, "رمز الدخول غير صحيح", "Wrong access code"));
            }
            failures = 0;
            for (Iterator<Map.Entry<String, Long>> it = sessions.entrySet().iterator(); it.hasNext(); ) {
                if (it.next().getValue() < now) it.remove();
            }
            if (sessions.size() > 20) sessions.clear();
            byte[] t = new byte[24];
            rng.nextBytes(t);
            StringBuilder sb = new StringBuilder();
            for (byte b : t) sb.append(String.format("%02x", b & 0xff));
            sessions.put(sb.toString(), now + SESSION_MS);
            return new JSONObject().put("token", sb.toString());
        }
    }

    private boolean valid(String token) {
        if (token == null || token.length() == 0) return false;
        synchronized (sessions) {
            Long exp = sessions.get(token);
            if (exp == null) return false;
            if (exp < System.currentTimeMillis()) { sessions.remove(token); return false; }
            return true;
        }
    }

    // ------------------------------------------------------------------ sleep sounds
    private JSONObject soundState() throws Exception {
        RoomService s = RoomService.instance;
        JSONObject o = s == null ? new JSONObject().put("sounds", Sounds.json(ctx)) : s.soundState();
        java.io.File d = Sounds.dir(ctx);
        return o.put("freeMb", d.getUsableSpace() / (1024 * 1024)).put("maxMb", Sounds.MAX_FILE_BYTES / (1024 * 1024))
                .put("folder", d.getAbsolutePath());
    }

    /** Runs on the main thread and waits for it (up to 3 s). */
    private static void onMain(Runnable r) {
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final Runnable job = r;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            public void run() { try { job.run(); } finally { done.countDown(); } }
        });
        try { done.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
    }

    private void refreshSounds() {
        onMain(new Runnable() {
            public void run() { RoomService s = RoomService.instance; if (s != null) s.soundsChanged(); }
        });
    }

    private String deleteSound(String key) throws Exception {
        Sounds.Sound snd = Sounds.find(ctx, key);
        if (snd == null || !snd.userFile()) return Prefs.tr(ctx, "هذا الصوت لا يُحذف", "This sound cannot be deleted");
        RoomService s = RoomService.instance;
        if (s != null && key.equals(s.soundState().optString("playing"))) {
            onMain(new Runnable() { public void run() { RoomService r = RoomService.instance; if (r != null) r.stopSound(); } });
        }
        boolean ok = snd.file.delete();
        refreshSounds();
        return ok ? null : Prefs.tr(ctx, "تعذّر حذف الملف", "Could not delete the file");
    }

    private int userFiles() {
        int n = 0;
        for (Sounds.Sound x : Sounds.list(ctx)) if (x.userFile()) n++;
        return n;
    }

    /** POST /api/photo/upload with the picture as the raw body. */
    private void uploadPhoto(InputStream in, OutputStream out, String token, long len) throws Exception {
        if (!valid(token)) { json(out, 401, new JSONObject().put("error", "login")); return; }
        JSONObject r = new JSONObject();
        try {
            BabyPhoto.save(ctx, in, Math.max(0, len));
            photoChanged();
        } catch (BabyPhoto.Bad e) {
            r.put("error", e.getMessage());
        }
        json(out, 200, r.put("photo", BabyPhoto.version(ctx)));
    }

    private static void photoChanged() {
        onMain(new Runnable() { public void run() { RoomService.Ui u = RoomService.ui; if (u != null) u.applyLayout(); } });
    }

    /** POST /api/sounds/upload?name=rain.mp3 with the file as the raw body. */
    private void upload(InputStream in, OutputStream out, String query, String token, long len) throws Exception {
        if (!valid(token)) { json(out, 401, new JSONObject().put("error", "login")); return; }
        String name = Sounds.cleanName(param(query, "name"));
        String err = null;
        java.io.File dir = Sounds.dir(ctx);
        if (name == null) err = Prefs.tr(ctx, "نوع الملف غير مدعوم. المدعوم: mp3 و ogg و m4a و aac و wav و flac",
                "Unsupported file type. Supported: mp3, ogg, m4a, aac, wav, flac");
        else if (len <= 0 || len > Sounds.MAX_FILE_BYTES) err = Prefs.tr(ctx, "حجم الملف أكبر من 80 MB", "The file is larger than 80 MB");
        else if (dir.getUsableSpace() < len + 50L * 1024 * 1024) err = Prefs.tr(ctx, "لا توجد مساحة كافية في الهاتف", "Not enough space on the phone");
        else if (userFiles() >= Sounds.MAX_FILES && !new java.io.File(dir, name).exists())
            err = Prefs.tr(ctx, "الحد الأقصى " + Sounds.MAX_FILES + " ملفاً", "At most " + Sounds.MAX_FILES + " files");
        if (err != null) { json(out, 200, new JSONObject().put("error", err)); return; }
        java.io.File tmp = new java.io.File(dir, ".upload-" + System.nanoTime() + ".tmp");
        java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp);
        long got = 0;
        try {
            byte[] buf = new byte[64 * 1024];
            while (got < len) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, len - got));
                if (r < 0) break;
                fo.write(buf, 0, r);
                got += r;
            }
        } finally {
            fo.close();
        }
        if (got != len) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            json(out, 200, new JSONObject().put("error", Prefs.tr(ctx, "انقطع الرفع، حاول مرة أخرى", "The upload was cut off; try again")));
            return;
        }
        java.io.File dest = new java.io.File(dir, name);
        //noinspection ResultOfMethodCallIgnored
        dest.delete();
        if (!tmp.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            json(out, 200, new JSONObject().put("error", Prefs.tr(ctx, "تعذّر حفظ الملف", "Could not save the file")));
            return;
        }
        Log.i(TAG, "sound uploaded: " + name + " (" + len + " bytes)");
        refreshSounds();
        json(out, 200, soundState().put("added", name));
    }

    /** Ends every web session (the access code changed). */
    void logoutAll() { synchronized (sessions) { sessions.clear(); } }

    private byte[] asset(String name) throws IOException {
        InputStream in = ctx.getAssets().open(name);
        try { return all(in); } finally { in.close(); }
    }

    private static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int r;
        while ((r = in.read(b)) > 0) o.write(b, 0, r);
        return o.toByteArray();
    }

    private static String param(String query, String name) throws Exception {
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(name)) return URLDecoder.decode(kv.substring(i + 1), "UTF-8");
        }
        return "";
    }

    private static void json(OutputStream out, int code, JSONObject o) throws IOException {
        send(out, code, "application/json; charset=utf-8", o.toString().getBytes(UTF8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String status = code == 200 ? "OK" : code == 401 ? "Unauthorized" : code == 404 ? "Not Found" : "Error";
        String head = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(UTF8));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) throw new IOException("line too long");
        }
        return c < 0 && sb.length() == 0 ? null : sb.toString();
    }
}
