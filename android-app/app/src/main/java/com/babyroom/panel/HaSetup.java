package com.babyroom.panel;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Sets Home Assistant up from the app, so no YAML file has to be copied: the feeding and diaper log (two date helpers
 * and two counters), the vaccine and the weight and height lists, and the alerts (automations for crying and a hot battery). Needs an administrator's token.
 * What already exists is kept. Everything here runs on a background thread.
 */
final class HaSetup {
    private HaSetup() {}

    /** The signed-in user is not an administrator. */
    static final class NeedAdmin extends HaAuth.AuthException {
        NeedAdmin() { super(Prefs.trs("هذا يحتاج حساب مدير (admin) في Home Assistant", "This needs an admin account in Home Assistant")); }
    }

    // ------------------------------------------------------------------ feeding and diaper log
    /** {domain, name it is created with (Home Assistant makes the id from it), name shown, icon}. */
    private static String[][] helpers() {
        return new String[][]{
                {"input_datetime", "Baby Room Last Feeding", Prefs.trs("آخر رضعة", "Last feeding"), "mdi:baby-bottle-outline"},
                {"input_datetime", "Baby Room Last Diaper", Prefs.trs("آخر تغيير حفاض", "Last diaper change"), "mdi:baby-face-outline"},
                {"counter", "Baby Room Feedings Today", Prefs.trs("رضعات اليوم", "Feedings today"), "mdi:baby-bottle"},
                {"counter", "Baby Room Diapers Today", Prefs.trs("حفاضات اليوم", "Diapers today"), "mdi:counter"}};
    }

    /** Every log of the panel: feeding and diapers, vaccines, weight and height.
     *  @return how many things were created (0 = all were there). */
    static int createLogs(String origin, String token) throws Exception {
        int made = createLog(origin, token);
        JSONArray all = states(origin, token);
        for (String list : new String[]{"Baby Vaccines", "Baby Measurements"}) {
            String id = "todo." + list.toLowerCase(Locale.ROOT).replace(' ', '_');
            boolean have = false;
            for (int i = 0; i < all.length(); i++) have |= id.equals(all.getJSONObject(i).optString("entity_id"));
            if (have) continue;
            HaAuth.createTodoList(origin, token, list);
            made++;
        }
        return made;
    }

    /** Only the feeding and diaper log.
     *  @return how many things were created (0 = all were there). */
    static int createLog(String origin, String token) throws Exception {
        List<String> have = new ArrayList<>();
        JSONArray all = states(origin, token);
        for (int i = 0; i < all.length(); i++) have.add(all.getJSONObject(i).optString("entity_id"));
        int made = 0;
        Ws ws = null;
        try {
            for (String[] x : helpers()) {
                String key = x[1].toLowerCase(Locale.ROOT).replace(' ', '_'), id = x[0] + "." + key;
                if (have.contains(id)) continue;
                if (ws == null) ws = new Ws(origin, token);
                JSONObject m = new JSONObject().put("type", x[0] + "/create").put("name", x[1]).put("icon", x[3]);
                boolean date = x[0].equals("input_datetime");
                if (date) m.put("has_date", true).put("has_time", true);
                else m.put("initial", 0).put("step", 1).put("restore", true);
                JSONObject r = ws.ask(m);
                if (!key.equals(r.optString("id")))
                    throw new HaAuth.AuthException(Prefs.trs("الاسم مستعمل في Home Assistant: ", "This name is already used in Home Assistant: ") + id);
                made++;
                // Only a nicer name, in the app's language: the log works without it.
                try { ws.ask(new JSONObject().put("type", "config/entity_registry/update").put("entity_id", id).put("name", x[2])); }
                catch (HaAuth.AuthException ignored) {}
                // A new date helper starts at today 00:00; an old date tells the panel that nothing was logged yet.
                if (date) ws.ask(new JSONObject().put("type", "call_service").put("domain", x[0]).put("service", "set_datetime")
                        .put("service_data", new JSONObject().put("entity_id", id).put("datetime", "2000-01-01 00:00:00")));
            }
        } finally {
            if (ws != null) ws.close();
        }
        return made;
    }

    // ------------------------------------------------------------------ alerts
    /** The phones with the Home Assistant app: the "mobile_app_…" notify services. */
    static List<String> phones(String origin, String token) throws Exception {
        List<String> out = new ArrayList<>();
        JSONArray a = new JSONArray(http("GET", origin + "api/services", null, token));
        for (int i = 0; i < a.length(); i++) {
            JSONObject d = a.getJSONObject(i);
            JSONObject s = "notify".equals(d.optString("domain")) ? d.optJSONObject("services") : null;
            if (s == null) continue;
            for (Iterator<String> it = s.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.startsWith("mobile_app_")) out.add(k);
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * @param slug  the device's name in Home Assistant, like "baby_room"
     * @param phone a name from phones(), or "" for an alert inside Home Assistant only
     * @return a message for the user
     */
    static String createAlerts(String origin, String token, String slug, String phone) throws Exception {
        JSONArray all = states(origin, token);
        String cry = entity(all, "binary_sensor.", slug, "_crying"), hot = entity(all, "sensor.", slug, "_battery_temperature");
        if (cry == null && hot == null)
            throw new HaAuth.AuthException(Prefs.trs("لم يُعثر على هذا الجهاز في Home Assistant. أضفه أولاً من الإعدادات > الأجهزة والخدمات > ESPHome",
                    "This device was not found in Home Assistant. Add it first in Settings > Devices & services > ESPHome"));
        List<String> made = new ArrayList<>();
        int kept = 0;
        String room = Prefs.trs("غرفة الطفل", "Baby's room") + " - ";
        if (cry != null) {
            String title = Prefs.trs("👶 الطفل يبكي", "👶 The baby is crying");
            String msg = Prefs.trs("سمع جهاز الغرفة بكاءً الساعة ", "The room's device heard crying at ") + "{{ now().strftime('%H:%M') }}";
            JSONArray act = new JSONArray().put(service("persistent_notification.create", new JSONObject()
                    .put("notification_id", slug + "_crying").put("title", title).put("message", msg)));
            if (phone.length() > 0) act.put(service("notify." + phone, new JSONObject().put("title", title).put("message", msg)
                    .put("data", new JSONObject().put("ttl", 0).put("priority", "high").put("tag", slug + "_crying")
                            .put("push", new JSONObject().put("interruption-level", "time-sensitive")))));
            act.put(new JSONObject().put("delay", "00:02:00"));   // no second alert within two minutes
            kept += save(origin, token, all, made, slug + "_crying_alert", room + Prefs.trs("تنبيه البكاء", "crying alert"),
                    new JSONObject().put("platform", "state").put("entity_id", cry).put("to", "on"), act);
            kept += save(origin, token, all, made, slug + "_crying_clear", room + Prefs.trs("إزالة تنبيه البكاء عند الهدوء", "clear the crying alert when quiet"),
                    new JSONObject().put("platform", "state").put("entity_id", cry).put("to", "off").put("for", "00:01:00"),
                    new JSONArray().put(service("persistent_notification.dismiss", new JSONObject().put("notification_id", slug + "_crying"))));
        }
        if (hot != null) {
            String title = Prefs.trs("🔥 جهاز غرفة الطفل ساخن", "🔥 The baby room's device is hot");
            String msg = Prefs.trs("افصل الشاحن وافحص البطارية. الحرارة: ", "Unplug the charger and check the battery. Temperature: ") + "{{ states('" + hot + "') }}°";
            JSONArray act = new JSONArray().put(service("persistent_notification.create", new JSONObject().put("title", title).put("message", msg)));
            if (phone.length() > 0) act.put(service("notify." + phone, new JSONObject().put("title", title).put("message", msg)));
            // The sensor follows Home Assistant's unit system.
            kept += save(origin, token, all, made, slug + "_panel_battery_hot", room + Prefs.trs("تنبيه حرارة البطارية", "hot battery alert"),
                    new JSONObject().put("platform", "numeric_state").put("entity_id", hot).put("above", fahrenheit(all, hot) ? 113 : 45).put("for", "00:05:00"), act);
        }
        if (!made.isEmpty() && !appeared(origin, token, made))
            throw new HaAuth.AuthException(Prefs.trs("حُفظت التنبيهات لكن Home Assistant لم يحمّلها. تأكد أن configuration.yaml فيه السطر automation: !include automations.yaml",
                    "The alerts were saved but Home Assistant did not load them. Check that configuration.yaml has the line automation: !include automations.yaml"));
        if (made.isEmpty()) return Prefs.trs("التنبيهات موجودة من قبل في ملف baby_room.yaml، فلم يتغير شيء", "The alerts already exist in your baby_room.yaml file, so nothing was changed");
        String s = Prefs.trs("✓ أُضيفت التنبيهات إلى Home Assistant", "✓ The alerts were added to Home Assistant");
        if (kept > 0) s += ". " + Prefs.trs("بقي ما كان منها في ملف baby_room.yaml كما هو", "The ones in your baby_room.yaml file were left as they are");
        if (cry == null) s += ". " + Prefs.trs("لم يُعثر على حساس البكاء", "The crying sensor was not found");
        return s;
    }

    private static JSONObject service(String name, JSONObject data) throws Exception {
        return new JSONObject().put("service", name).put("data", data);
    }

    private static JSONArray states(String origin, String token) throws Exception {
        return new JSONArray(http("GET", origin + "api/states", null, token));
    }

    /** This device's entity; if the crying sensor's id was changed, the only one that ends the same way. */
    private static String entity(JSONArray all, String domain, String slug, String end) throws Exception {
        String only = null;
        int n = 0;
        for (int i = 0; i < all.length(); i++) {
            String id = all.getJSONObject(i).optString("entity_id");
            if (id.equals(domain + slug + end)) return id;
            if (end.equals("_crying") && id.startsWith(domain) && id.endsWith(end)) { only = id; n++; }
        }
        return n == 1 ? only : null;
    }

    private static boolean fahrenheit(JSONArray all, String id) throws Exception {
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i), a = e.optJSONObject("attributes");
            if (id.equals(e.optString("entity_id")) && a != null) return a.optString("unit_of_measurement").endsWith("F");
        }
        return false;
    }

    private static boolean loaded(JSONArray all, String id) throws Exception {
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i), a = e.optJSONObject("attributes");
            if (e.optString("entity_id").startsWith("automation.") && a != null && id.equals(a.optString("id"))) return true;
        }
        return false;
    }

    /** Creates or updates one automation. One that comes from a YAML package is left alone (returns 1). */
    private static int save(String origin, String token, JSONArray all, List<String> made, String id, String alias, JSONObject trigger, JSONArray action) throws Exception {
        String url = origin + "api/config/automation/config/" + id;
        if (loaded(all, id)) {
            try { http("GET", url, null, token); }
            catch (Missing e) { return 1; }
        }
        // The older key names (platform, service) are understood by old and new Home Assistant versions.
        http("POST", url, new JSONObject().put("alias", alias).put("mode", "single").put("trigger", new JSONArray().put(trigger))
                .put("condition", new JSONArray()).put("action", action).toString(), token);
        made.add(id);
        return 0;
    }

    private static boolean appeared(String origin, String token, List<String> ids) throws Exception {
        for (int t = 0; t < 8; t++) {
            Thread.sleep(700);
            JSONArray all = states(origin, token);
            boolean ok = true;
            for (String id : ids) ok &= loaded(all, id);
            if (ok) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ an administrator's sign-in, used once
    /** Ends the sign-in made for one job, so no token stays behind. */
    static void revoke(String origin, String auth) {
        try {
            String form = "action=revoke&token=" + URLEncoder.encode(new JSONObject(auth).optString("refresh_token"), "UTF-8");
            HttpURLConnection h = open(origin + "auth/token");
            try {
                h.setRequestMethod("POST");
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                OutputStream o = h.getOutputStream();
                o.write(form.getBytes("UTF-8"));
                o.close();
                h.getResponseCode();
            } finally {
                h.disconnect();
            }
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ HTTP
    private static final class Missing extends IOException {}

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        return h;
    }

    private static String http(String method, String url, String body, String token) throws Exception {
        HttpURLConnection h = open(url);
        try {
            h.setRequestMethod(method);
            h.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/json");
                OutputStream o = h.getOutputStream();
                o.write(body.getBytes("UTF-8"));
                o.close();
            }
            int code = h.getResponseCode();
            if (code == 401 || code == 403) throw new NeedAdmin();
            if (code == 404) throw new Missing();
            if (code >= 400) throw new HaAuth.AuthException(Prefs.trs("خطأ من Home Assistant (", "Home Assistant error (") + code + ")");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            InputStream in = h.getInputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    // ------------------------------------------------------------------ WebSocket (helpers can only be created through it)
    private static final class Ws {
        private final Socket s;
        private final DataInputStream in;
        private final OutputStream out;
        private final SecureRandom rnd = new SecureRandom();
        private int id = 1;

        Ws(String origin, String token) throws Exception {
            URL u = new URL(origin + "api/websocket");
            boolean tls = "https".equalsIgnoreCase(u.getProtocol());
            int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
            Socket sock = new Socket();
            boolean ready = false;
            try {
                sock.connect(new InetSocketAddress(u.getHost(), port), 10000);
                sock.setSoTimeout(15000);
                if (tls) {
                    SSLSocket t = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(sock, u.getHost(), port, true);
                    sock = t;
                    t.startHandshake();
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(u.getHost(), t.getSession())) throw new IOException("certificate");
                }
                s = sock;
                in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
                out = s.getOutputStream();
                byte[] k = new byte[16];
                rnd.nextBytes(k);
                String host = u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
                out.write(("GET " + u.getFile() + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                        + Base64.encodeToString(k, Base64.NO_WRAP) + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes("UTF-8"));
                out.flush();
                StringBuilder head = new StringBuilder();
                while (head.indexOf("\r\n\r\n") < 0) {
                    head.append((char) in.readUnsignedByte());
                    if (head.length() > 16384) throw new IOException("handshake");
                }
                if (!head.toString().startsWith("HTTP/1.1 101")) throw new IOException("handshake");
                read();   // auth_required
                send(new JSONObject().put("type", "auth").put("access_token", token));
                if (!"auth_ok".equals(read().optString("type"))) throw new NeedAdmin();
                ready = true;
            } finally {
                if (!ready) try { sock.close(); } catch (IOException ignored) {}
            }
        }

        /** Sends a command and returns its result. */
        JSONObject ask(JSONObject m) throws Exception {
            int n = id++;
            send(m.put("id", n));
            for (;;) {
                JSONObject r = read();
                if (r.optInt("id") != n || !"result".equals(r.optString("type"))) continue;
                if (r.optBoolean("success")) {
                    JSONObject v = r.optJSONObject("result");
                    return v == null ? new JSONObject() : v;
                }
                JSONObject e = r.optJSONObject("error");
                if (e != null && "unauthorized".equals(e.optString("code"))) throw new NeedAdmin();
                throw new HaAuth.AuthException("Home Assistant: " + (e == null ? "?" : e.optString("message")));
            }
        }

        private void send(JSONObject m) throws Exception { frame(1, m.toString().getBytes("UTF-8")); }

        private void frame(int op, byte[] p) throws IOException {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(0x80 | op);
            if (p.length < 126) o.write(0x80 | p.length);
            else if (p.length < 65536) { o.write(0x80 | 126); o.write(p.length >> 8); o.write(p.length); }
            else throw new IOException("too long");
            byte[] k = new byte[4];
            rnd.nextBytes(k);
            o.write(k);
            for (int i = 0; i < p.length; i++) o.write(p[i] ^ k[i & 3]);
            out.write(o.toByteArray());
            out.flush();
        }

        private JSONObject read() throws Exception {
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            for (;;) {
                int a = in.readUnsignedByte(), b = in.readUnsignedByte(), op = a & 15;
                long len = b & 127;
                if (len == 126) len = in.readUnsignedShort();
                else if (len == 127) len = in.readLong();
                if (len < 0 || len + msg.size() > 8 << 20) throw new IOException("too long");
                byte[] p = new byte[(int) len];
                in.readFully(p);
                if (op == 8) throw new IOException("closed");
                if (op == 9) { frame(10, p); continue; }
                if (op == 10) continue;
                msg.write(p);
                if ((a & 0x80) != 0) return new JSONObject(msg.toString("UTF-8"));
            }
        }

        void close() { try { s.close(); } catch (IOException ignored) {} }
    }
}
