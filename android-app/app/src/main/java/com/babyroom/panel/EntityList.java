package com.babyroom.panel;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Entities from Home Assistant that fit a panel role (temperature sensors, lights…), likeliest first. */
final class EntityList {
    private EntityList() {}

    static String[] role(String key) {
        for (String[] r : Prefs.ROLES) if (r[0].equals(key)) return r;
        return null;
    }

    /** Background thread. Items: {"id","name","state"} (state includes the unit). */
    static List<JSONObject> fetch(Context c, String roleKey) throws Exception {
        if ("any".equals(roleKey)) return any(c);
        String[] role = role(roleKey);
        if (role == null) throw new HaAuth.AuthException(Prefs.trs("نوع غير معروف", "Unknown type"));
        JSONArray all = HaAuth.states(c);
        List<JSONObject> exact = new ArrayList<>(), loose = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i);
            String id = e.getString("entity_id");
            if (!id.startsWith(role[2] + ".")) continue;
            JSONObject a = e.optJSONObject("attributes");
            String fn = a == null ? "" : a.optString("friendly_name", "");
            String dc = a == null ? "" : a.optString("device_class", "");
            String unit = a == null ? "" : a.optString("unit_of_measurement", "");
            JSONObject it = new JSONObject();
            it.put("id", id);
            it.put("name", fn.length() > 0 ? fn : id);
            it.put("state", e.optString("state") + (unit.length() > 0 ? " " + unit : ""));
            if (role[3].length() == 0 || role[3].equals(dc)) exact.add(it); else loose.add(it);
        }
        List<JSONObject> out = exact.isEmpty() ? loose : exact;
        Collections.sort(out, new Comparator<JSONObject>() {
            int rank(String id) {
                String x = id.toLowerCase(Locale.ROOT);
                return x.contains("nursery") || x.contains("baby") || x.contains("bedroom") ? 0 : 1;
            }
            public int compare(JSONObject p, JSONObject q) {
                String a = p.optString("id"), b = q.optString("id");
                int r = rank(a) - rank(b);
                return r != 0 ? r : a.compareTo(b);
            }
        });
        return out;
    }

    /** Domains that make no sense on the panel (and no cameras: the panel shows none). */
    private static final String[] SKIP = {"camera", "image", "update", "zone", "tts", "stt", "conversation", "event",
            "todo", "wake_word", "assist_satellite", "persistent_notification", "sun", "calendar", "ai_task", "notify"};

    /** Every entity worth showing, for the "extra entities" picker, sorted by domain and name. */
    static List<JSONObject> any(Context c) throws Exception {
        JSONArray all = HaAuth.states(c);
        List<JSONObject> out = new ArrayList<>();
        outer:
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i);
            String id = e.getString("entity_id");
            String dom = id.substring(0, Math.max(0, id.indexOf('.')));
            for (String sk : SKIP) if (sk.equals(dom)) continue outer;
            JSONObject a = e.optJSONObject("attributes");
            String fn = a == null ? "" : a.optString("friendly_name", "");
            String unit = a == null ? "" : a.optString("unit_of_measurement", "");
            JSONObject it = new JSONObject();
            it.put("id", id);
            it.put("name", fn.length() > 0 ? fn : id);
            it.put("state", e.optString("state") + (unit.length() > 0 ? " " + unit : ""));
            out.add(it);
        }
        Collections.sort(out, new Comparator<JSONObject>() {
            public int compare(JSONObject p, JSONObject q) {
                String a = p.optString("id"), b = q.optString("id");
                int r = a.substring(0, a.indexOf('.')).compareTo(b.substring(0, b.indexOf('.')));
                return r != 0 ? r : p.optString("name").compareToIgnoreCase(q.optString("name"));
            }
        });
        return out;
    }
}
