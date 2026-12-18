package com.babyroom.panel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * Logs in to Home Assistant with username/password using HA's own login flow
 * (the same one its web frontend uses) and returns tokens as JSON in the format
 * the panel page expects: {access_token, refresh_token, expires, llt}.
 */
final class HaAuth {
    private HaAuth() {}

    static final class AuthException extends Exception {
        AuthException(String msg) { super(msg); }
    }

    /** Must run on a background thread. */
    static String login(String baseUrl, String user, String pass) throws Exception {
        String origin = Prefs.origin(baseUrl);
        JSONObject start = new JSONObject();
        start.put("client_id", origin);
        start.put("handler", new JSONArray().put("homeassistant").put(JSONObject.NULL));
        start.put("redirect_uri", origin);
        JSONObject flow = postJson(origin + "auth/login_flow", start);
        String flowId = flow.optString("flow_id", "");
        if (flowId.length() == 0) throw new AuthException(Prefs.trs("تعذّر بدء تسجيل الدخول", "Could not start sign-in"));

        JSONObject creds = new JSONObject();
        creds.put("client_id", origin);
        creds.put("username", user);
        creds.put("password", pass);
        JSONObject step = postJson(origin + "auth/login_flow/" + flowId, creds);
        if (!"create_entry".equals(step.optString("type"))) {
            if ("mfa".equals(step.optString("step_id"))) throw new AuthException(Prefs.trs("هذا المستخدم عليه مصادقة ثنائية؛ استعمل مستخدماً بدونها", "This user has two-factor authentication; use a user without it"));
            throw new AuthException(Prefs.trs("اسم المستخدم أو كلمة المرور غير صحيحة", "Wrong username or password"));
        }
        String code = step.getString("result");

        String form = "grant_type=authorization_code&code=" + URLEncoder.encode(code, "UTF-8")
                + "&client_id=" + URLEncoder.encode(origin, "UTF-8");
        JSONObject tok = post(origin + "auth/token", form, "application/x-www-form-urlencoded");
        if (!tok.has("access_token")) throw new AuthException(Prefs.trs("تعذّر الحصول على رمز الدخول", "Could not get the access token"));

        JSONObject auth = new JSONObject();
        auth.put("access_token", tok.getString("access_token"));
        auth.put("refresh_token", tok.optString("refresh_token", ""));
        auth.put("expires", System.currentTimeMillis() + tok.optLong("expires_in", 1800) * 1000L);
        auth.put("llt", false);
        return auth.toString();
    }

    /** A valid access token from the saved login, refreshed if needed (background thread). */
    static String accessToken(android.content.Context c) throws Exception {
        String saved = Prefs.auth(c);
        if (saved.length() == 0) throw new AuthException(Prefs.trs("سجّل الدخول أولاً", "Sign in first"));
        JSONObject a = new JSONObject(saved);
        if (a.optBoolean("llt") || a.optLong("expires") - System.currentTimeMillis() > 60000) return a.getString("access_token");
        String origin = Prefs.origin(Prefs.baseUrl(c));
        String form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(a.optString("refresh_token"), "UTF-8")
                + "&client_id=" + URLEncoder.encode(origin, "UTF-8");
        JSONObject tok = post(origin + "auth/token", form, "application/x-www-form-urlencoded");
        if (!tok.has("access_token")) throw new AuthException(Prefs.trs("انتهى الدخول، سجّل الدخول من جديد", "The sign-in expired; sign in again"));
        a.put("access_token", tok.getString("access_token"));
        a.put("expires", System.currentTimeMillis() + tok.optLong("expires_in", 1800) * 1000L);
        Prefs.setAuth(c, a.toString());
        return a.getString("access_token");
    }

    /** All entity states from Home Assistant: GET /api/states (background thread). */
    static JSONArray states(android.content.Context c) throws Exception {
        String token = accessToken(c);
        HttpURLConnection h = (HttpURLConnection) new URL(Prefs.origin(Prefs.baseUrl(c)) + "api/states").openConnection();
        try {
            h.setConnectTimeout(10000);
            h.setReadTimeout(20000);
            h.setRequestProperty("Authorization", "Bearer " + token);
            int code = h.getResponseCode();
            if (code >= 400) throw new AuthException(Prefs.trs("خطأ من Home Assistant (", "Home Assistant error (") + code + ")");
            InputStream is = h.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            return new JSONArray(bo.toString("UTF-8"));
        } finally {
            h.disconnect();
        }
    }

    /** Adds a "Local To-do" list to Home Assistant (as the signed-in user, who must be an admin).
     *  The list "Baby Vaccines" becomes todo.baby_vaccines. Background thread. */
    static void createTodoList(android.content.Context c, String name) throws Exception {
        String token = accessToken(c), base = Prefs.origin(Prefs.baseUrl(c)) + "api/config/config_entries/flow";
        JSONObject f = post(base, new JSONObject().put("handler", "local_todo").put("show_advanced_options", false).toString(),
                "application/json", token);
        String id = f.optString("flow_id");
        if (id.length() == 0) throw new AuthException(Prefs.trs("تعذّر إنشاء القائمة", "Could not create the list"));
        JSONObject r = post(base + "/" + id, new JSONObject().put("todo_list_name", name).toString(), "application/json", token);
        if (!"create_entry".equals(r.optString("type")))
            throw new AuthException(Prefs.trs("تعذّر إنشاء القائمة", "Could not create the list") + " (" + r.optString("reason", r.optString("type")) + ")");
    }

    private static JSONObject postJson(String url, JSONObject body) throws Exception {
        return post(url, body.toString(), "application/json");
    }

    private static JSONObject post(String url, String body, String type) throws Exception {
        return post(url, body, type, null);
    }

    private static JSONObject post(String url, String body, String type, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", type);
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
            int code = c.getResponseCode();
            InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                is.close();
            }
            String txt = bo.toString("UTF-8");
            if (code == 401 || code == 403) throw new AuthException(Prefs.trs("هذا يحتاج حساب مدير (admin) في Home Assistant", "This needs an admin account in Home Assistant"));
            if (code >= 400) throw new AuthException(Prefs.trs("خطأ من Home Assistant (", "Home Assistant error (") + code + ")");
            return txt.length() == 0 ? new JSONObject() : new JSONObject(txt);
        } finally {
            c.disconnect();
        }
    }
}
