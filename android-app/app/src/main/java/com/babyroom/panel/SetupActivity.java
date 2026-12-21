package com.babyroom.panel;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

/**
 * First-run setup wizard (assets/setup.html, same theme as the panel):
 * HA login, the baby card, entities, screen, battery, adding to HA as ESPHome, optional kiosk lock.
 * Shown after the first install, and again from the settings ("إعادة معالج الإعداد").
 */
public class SetupActivity extends Activity {
    /** The app password was chosen in this run of the wizard. */
    private volatile boolean passwordChosen;
    private final Handler h = new Handler(Looper.getMainLooper());
    private WebView web;
    private static final int REQ_OPEN = 42, REQ_PHOTO = 43;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RoomService.start(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(0xFF, 0xF1, 0xF6));
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "SetupApp");
        web.setWebViewClient(new WebViewClient() {
            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) { return true; }   // the wizard never navigates
        });
        setContentView(web);
        Compat.fullScreen(this);
        web.loadUrl("file:///android_asset/setup.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT >= 19) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    public void onBackPressed() {
        // Back goes to the previous step; on the first step it does nothing (the wizard must be finished).
        js("window.goBack && window.goBack()");
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private void js(final String code) {
        h.post(new Runnable() {
            public void run() {
                if (web == null) return;
                if (Build.VERSION.SDK_INT >= 19) web.evaluateJavascript(code, null);
                else web.loadUrl("javascript:" + code);
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if ((req != REQ_OPEN && req != REQ_PHOTO) || result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (req == REQ_PHOTO) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        java.io.InputStream in = getContentResolver().openInputStream(uri);
                        if (in == null) throw new java.io.IOException();
                        try { BabyPhoto.save(SetupActivity.this, in, -1); } finally { in.close(); }
                        callback("photo", true, "");
                        h.post(new Runnable() { public void run() { layoutChanged(); } });
                    } catch (BabyPhoto.Bad e) {
                        callback("photo", false, e.getMessage());
                    } catch (Exception e) {
                        callback("photo", false, Prefs.tr(SetupActivity.this, "تعذّرت قراءة الملف", "Could not read the file"));
                    }
                }
            }).start();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    String note = Backup.restore(SetupActivity.this, Backup.read(SetupActivity.this, uri));
                    callback("restore", true, note);
                } catch (Backup.Bad e) {
                    callback("restore", false, e.getMessage());
                } catch (Exception e) {
                    callback("restore", false, Prefs.tr(SetupActivity.this, "تعذّرت قراءة الملف", "Could not read the file"));
                }
            }
        }).start();
    }

    private void callback(String kind, boolean ok, String data) {
        js("window.onSetup(" + JSONObject.quote(kind) + "," + ok + "," + JSONObject.quote(data == null ? "" : data) + ")");
    }

    private void layoutChanged() {
        RoomService s = RoomService.instance;
        if (s != null) s.publishLayout();
        RoomService.Ui u = RoomService.ui;
        if (u != null) u.applyLayout();
    }

    @SuppressWarnings("deprecation")
    private String wifiIp() {
        String ip = Compat.localIp(this);
        return ip.length() > 0 ? ip : Prefs.tr(this, "غير متصل بالشبكة", "Not on the network");
    }

    /** window.SetupApp in setup.html. The page is the app's own asset, and the WebView never navigates elsewhere. */
    private final class Bridge {
        @JavascriptInterface
        public String getState() {
            SetupActivity c = SetupActivity.this;
            try {
                JSONObject o = new JSONObject();
                o.put("url", Prefs.baseUrl(c));
                o.put("deviceName", Prefs.deviceName(c));
                o.put("slug", Prefs.slug(Prefs.deviceName(c)));
                o.put("loggedIn", Prefs.loggedIn(c));
                o.put("babyName", Prefs.babyName(c));
                o.put("birth", Prefs.birth(c));
                o.put("photo", BabyPhoto.version(c));
                JSONObject ent = new JSONObject();
                for (String[] r : Prefs.ROLES) ent.put(r[0], Prefs.entity(c, r[0]));
                o.put("ent", ent);
                JSONArray els = new JSONArray();
                for (int i = 0; i < Prefs.ELEMENTS.length; i++) {
                    els.put(new JSONObject().put("key", Prefs.ELEMENTS[i]).put("name", Prefs.elementName(c, i))
                            .put("on", Prefs.shown(c, Prefs.ELEMENTS[i])));
                }
                o.put("elements", els);
                o.put("saver", Prefs.saver(c));
                o.put("lang", Prefs.lang(c));
                o.put("saverStyle", Prefs.saverStyle(c));
                JSONArray styles = new JSONArray();
                for (int i = 0; i < Prefs.SAVER_STYLES.length; i++) {
                    styles.put(new JSONObject().put("key", Prefs.SAVER_STYLES[i]).put("name", Prefs.saverName(c, i)));
                }
                o.put("styles", styles);
                o.put("saverMinutes", Math.round(Prefs.saverMinutes(c)));
                o.put("pickup", Prefs.wakeOnPickup(c));
                o.put("ip", wifiIp());
                RoomService s = RoomService.instance;
                o.put("clients", s == null ? 0 : s.clientCount());
                o.put("port", s == null || s.port == 0 ? Prefs.API_PORT : s.port);
                o.put("encryption", Prefs.encryption(c));
                o.put("key", Prefs.apiKey(c));
                o.put("webOn", Prefs.webEnabled(c));
                o.put("webUrl", "http://" + o.optString("ip") + ":" + (s == null || s.webPort() == 0 ? Prefs.WEB_PORT : s.webPort()));
                boolean exempt = true;
                if (Build.VERSION.SDK_INT >= 23) {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    exempt = pm.isIgnoringBatteryOptimizations(getPackageName());
                }
                o.put("batteryExempt", exempt);
                o.put("overlayNeeded", Compat.needsOverlayPermission());
                o.put("overlayOk", Compat.canOpenFromBackground(c));
                o.put("owner", Kiosk.isOwner(c));
                o.put("hasPin", Prefs.pinHash(c).length() > 0);
                o.put("adb", Kiosk.ADB_COMMAND);
                o.put("startStep", Prefs.loggedIn(c) ? 1 : 0);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void login(final String url, final String user, final String pass, final String name) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        final String auth = HaAuth.login(url, user, pass);
                        h.post(new Runnable() {
                            public void run() {
                                boolean restart = !name.equals(Prefs.deviceName(SetupActivity.this));
                                Prefs.saveSettings(SetupActivity.this, url, Prefs.DEFAULT_PAGE, name);
                                Prefs.setAuth(SetupActivity.this, auth);
                                if (restart) RoomService.restart(SetupActivity.this);
                                callback("login", true, "");
                            }
                        });
                    } catch (HaAuth.AuthException e) {
                        callback("login", false, e.getMessage());
                    } catch (Exception e) {
                        callback("login", false, Prefs.tr(SetupActivity.this, "تعذّر الاتصال بـ Home Assistant. تأكد من العنوان وأن الهاتف على نفس الشبكة.", "Cannot reach Home Assistant. Check the address and that the phone is on the same network."));
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public String saveBaby(String name, String birth) {
            birth = birth == null ? "" : birth.trim();
            if (birth.length() > 0 && !birth.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) return Prefs.tr(SetupActivity.this, "تاريخ الميلاد غير صحيح", "The birth date is not valid");
            Prefs.setBaby(SetupActivity.this, name, birth);
            return "";
        }

        @JavascriptInterface
        public void loadEntities(final String role) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        List<JSONObject> list = EntityList.fetch(SetupActivity.this, role);
                        callback("entities", true, new JSONArray(list).toString());
                    } catch (HaAuth.AuthException e) {
                        callback("entities", false, e.getMessage());
                    } catch (Exception e) {
                        callback("entities", false, Prefs.tr(SetupActivity.this, "تعذّر جلب القائمة من Home Assistant", "Could not get the list from Home Assistant"));
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void setEntity(String role, String id) {
            if (EntityList.role(role) != null) Prefs.setEntity(SetupActivity.this, role, id == null ? "" : id.trim());
        }

        @JavascriptInterface
        public void setShown(String key, boolean on) {
            for (String k : Prefs.ELEMENTS) if (k.equals(key)) { Prefs.setShown(SetupActivity.this, key, on); layoutChanged(); }
        }

        @JavascriptInterface
        public void setSaver(boolean on) { Prefs.setSaver(SetupActivity.this, on); layoutChanged(); }

        @JavascriptInterface
        public void setSaverMinutes(int m) { Prefs.setSaverMinutes(SetupActivity.this, Math.max(1, Math.min(30, m))); layoutChanged(); }

        @JavascriptInterface
        public void setSaverStyle(String style) {
            if (Prefs.saverIndex(style) == 0 && !"baby".equals(style)) return;
            Prefs.setSaverStyle(SetupActivity.this, style);
            layoutChanged();
        }

        @JavascriptInterface
        public void setLang(String lang) {
            Prefs.setLang(SetupActivity.this, lang);
            RoomService s = RoomService.instance;
            if (s != null) { s.publishLayout(); s.updateNotification(); }
        }

        /** Settings from a backup file, on the wizard's first page (a new or reset device). */
        @JavascriptInterface
        public void restoreFile() {
            h.post(new Runnable() {
                public void run() {
                    try {
                        startActivityForResult(Backup.openIntent(), REQ_OPEN);
                    } catch (Exception e) {
                        callback("restore", false, Prefs.tr(SetupActivity.this, "لا يوجد تطبيق ملفات على هذا الجهاز. استعمل النسخ الاحتياطي من صفحة الويب", "This device has no files app. Use the backup on the web page"));
                    }
                }
            });
        }

        /** The baby's photo, on the wizard's baby page. Answers with onSetup("photo", …). */
        @JavascriptInterface
        public void pickPhoto() {
            h.post(new Runnable() {
                public void run() {
                    try {
                        startActivityForResult(BabyPhoto.openIntent(), REQ_PHOTO);
                    } catch (Exception e) {
                        callback("photo", false, Prefs.tr(SetupActivity.this, "لا يوجد تطبيق ملفات على هذا الجهاز. استعمل صفحة الويب لهذا", "This device has no files app. Do this on the web page"));
                    }
                }
            });
        }

        @JavascriptInterface
        public void copyKey() {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ESPHome key", Prefs.apiKey(SetupActivity.this)));
        }

        @JavascriptInterface
        public void setPickup(boolean on) { Prefs.setWakeOnPickup(SetupActivity.this, on); layoutChanged(); }

        @JavascriptInterface
        public void batteryExemption() {
            h.post(new Runnable() {
                public void run() {
                    if (Build.VERSION.SDK_INT < 23) return;
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    }
                }
            });
        }

        @JavascriptInterface
        public void overlayPermission() {
            h.post(new Runnable() { public void run() { Compat.requestOverlayPermission(SetupActivity.this); } });
        }

        /** The app password, chosen by the user: protects the settings and signs in to the web page. Never overwrites one. */
        @JavascriptInterface
        public String setPassword(String pass) {
            if (Prefs.hasPassword(SetupActivity.this)) return Prefs.tr(SetupActivity.this, "توجد كلمة سر؛ غيّرها من الإعدادات", "A password exists; change it in the settings");
            if (pass == null || pass.length() < Prefs.MIN_PASSWORD) return Prefs.tr(SetupActivity.this,
                    "كلمة السر " + Prefs.MIN_PASSWORD + " أحرف أو أرقام على الأقل", "The password needs at least " + Prefs.MIN_PASSWORD + " characters");
            Prefs.setPinHash(SetupActivity.this, Kiosk.hash(pass));
            passwordChosen = true;
            Prefs.setPinBypass(SetupActivity.this, false);
            Prefs.setTempUnlockUntil(SetupActivity.this, 0);
            h.post(new Runnable() {
                public void run() {
                    Kiosk.apply(SetupActivity.this);   // a device owner locks to the panel once a password exists
                    layoutChanged();
                }
            });
            return "";
        }

        /** Lock step: the lock uses the app password (set earlier in the wizard). */
        @JavascriptInterface
        public String setPin(String pin) {
            if (!Kiosk.isOwner(SetupActivity.this)) return Prefs.tr(SetupActivity.this, "التطبيق ليس مالك الجهاز بعد", "The app is not the device owner yet");
            String err = setPassword(pin);
            if (err.length() > 0) return err;
            Prefs.setKiosk(SetupActivity.this, true);
            return "";
        }

        /** The last page's button: opens the settings where Home Assistant is set up. Back returns to the wizard. */
        @JavascriptInterface
        public void haSetup() {
            h.post(new Runnable() {
                public void run() {
                    if (!Prefs.loggedIn(SetupActivity.this)) return;
                    Prefs.setSetupDone(SetupActivity.this, true);
                    LoginActivity.openHaSetup(SetupActivity.this, passwordChosen);
                }
            });
        }

        @JavascriptInterface
        public void done() {
            h.post(new Runnable() {
                public void run() {
                    if (!Prefs.loggedIn(SetupActivity.this)) return;
                    Prefs.setSetupDone(SetupActivity.this, true);
                    RoomService.Ui u = RoomService.ui;
                    if (u != null) u.reloadPage();
                    startActivity(new Intent(SetupActivity.this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK));
                    finish();
                }
            });
        }
    }
}
