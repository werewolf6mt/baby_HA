package com.babyroom.panel;

import org.json.JSONObject;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

/** Full-screen panel (WebView) that stays on; a black overlay acts as night mode on the AMOLED screen. */
public class MainActivity extends Activity implements RoomService.Ui {
    private final Handler h = new Handler(Looper.getMainLooper());
    private WebView web;
    private View nightOverlay;
    private volatile String currentUrl = "";
    private String origin;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!Prefs.ready(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        RoomService.start(this);
        origin = Prefs.origin(Prefs.baseUrl(this));
        pendingSaver = getIntent() != null && getIntent().getBooleanExtra("saver", false);
        pendingPreview = pendingSaver && getIntent().getBooleanExtra("preview", false);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        Compat.fullScreen(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        web.addJavascriptInterface(new Bridge(), "RoomApp");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                if (embedded && url != null && !url.endsWith("local/babyroom/panel.html") && !url.startsWith("data:")
                        && !url.startsWith("about:")) embedded = false;
                currentUrl = url;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (pendingSaver) { pendingSaver = false; h.postDelayed(new Runnable() { public void run() { showScreensaver(pendingPreview); } }, 1500); }
            }

            /** The baby's photo is a file in the app; nothing is asked from Home Assistant for it. */
            @SuppressWarnings("deprecation")
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, String url) {
                if (url == null || !url.startsWith(origin + BabyPhoto.PATH + "?")) return null;
                try {
                    return new android.webkit.WebResourceResponse(BabyPhoto.type(MainActivity.this), null,
                            new java.io.FileInputStream(BabyPhoto.file(MainActivity.this)));
                } catch (Exception e) {
                    return new android.webkit.WebResourceResponse("text/plain", "UTF-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url.startsWith("intent:")) {
                    // Like a browser: only apps that accept web links, never a chosen screen of this or another app.
                    try {
                        Intent i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                        i.addCategory(Intent.CATEGORY_BROWSABLE);
                        i.setComponent(null);
                        if (Build.VERSION.SDK_INT >= 15) i.setSelector(null);
                        startActivity(i);
                    } catch (Exception ignored) {}
                    return true;
                }
                // Only Home Assistant pages are shown inside the app.
                return !url.startsWith(origin);
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView v, int code, String desc, String url) {
                // Server busy or Wi-Fi not ready yet (after a reboot): try again shortly.
                h.removeCallbacks(retry);
                h.postDelayed(retry, 15000);
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        nightOverlay = new View(this);
        nightOverlay.setBackgroundColor(Color.BLACK);
        nightOverlay.setClickable(true);
        nightOverlay.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { peekFromNight(); }
        });
        root.addView(nightOverlay, new FrameLayout.LayoutParams(-1, -1));

        // Hidden settings corner: long-press the top-left corner for ~1 s.
        View corner = new View(this);
        corner.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                startActivity(new Intent(MainActivity.this, LoginActivity.class).putExtra("settings", true));
                return true;
            }
        });
        int s = (int) (64 * getResources().getDisplayMetrics().density);
        root.addView(corner, new FrameLayout.LayoutParams(s, s, Gravity.TOP | Gravity.LEFT));

        setContentView(root);
        loadPanel();
    }

    private volatile boolean embedded;

    /** Re-lock when a temporary exit ends, or when the lock is changed from Home Assistant. */
    private final Runnable kioskCheck = new Runnable() {
        public void run() {
            Kiosk.apply(MainActivity.this);
            h.postDelayed(this, 60000);
        }
    };

    @Override
    protected void onPause() {
        h.removeCallbacks(kioskCheck);
        super.onPause();
    }

    @Override
    public void applyKiosk() {
        h.post(new Runnable() { public void run() { Kiosk.apply(MainActivity.this); } });
    }

    /**
     * The panel is built into the app (assets/panel.html). It is loaded with Home Assistant's address as
     * its base, so it talks to HA as if it were served by HA: nothing has to be copied to the server.
     * A custom page (e.g. an HA dashboard path) set in the settings is loaded from HA instead.
     */
    private void loadPanel() {
        if (web == null) return;
        origin = Prefs.origin(Prefs.baseUrl(this));
        if (!Prefs.builtInPage(this)) {
            embedded = false;
            web.loadUrl(Prefs.pageUrl(this));
            return;
        }
        try {
            java.io.InputStream is = getAssets().open("panel.html");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            embedded = true;
            String page = origin + "local/babyroom/panel.html";
            // lang.js is in the app too, not on the server: put it inside the page
            String html = bo.toString("UTF-8").replace("<script src=\"lang.js\"></script>", "<script>" + Lang.page(this) + "</script>");
            web.loadDataWithBaseURL(page, html, "text/html", "UTF-8", page);
        } catch (Exception e) {
            embedded = false;
            web.loadUrl(Prefs.pageUrl(this));
        }
    }

    private final Runnable retry = new Runnable() {
        public void run() { loadPanel(); }
    };

    private boolean peeking;
    private volatile boolean saverOn;

    private final Runnable endPeek = new Runnable() {
        public void run() { peeking = false; applyScreen(); }
    };

    /** A tap on the black night screen shows the panel for 30 seconds. */
    private void peekFromNight() {
        peeking = true;
        applyScreen();
        h.removeCallbacks(endPeek);
        h.postDelayed(endPeek, 30000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        RoomService.ui = this;
        RoomService s = RoomService.instance;
        if (!askMicrophone() && s != null) s.cryResume();
        hideSystemUi();
        applyScreen();
        Kiosk.apply(this);
        h.removeCallbacks(kioskCheck);
        h.postDelayed(kioskCheck, 60000);
    }

    @Override
    protected void onDestroy() {
        if (RoomService.ui == this) RoomService.ui = null;
        h.removeCallbacksAndMessages(null);
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        // otherwise stay: this is a wall panel
    }

    private void hideSystemUi() {
        if (Build.VERSION.SDK_INT >= 19) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    /** Apply brightness and night mode (from Home Assistant or saved settings). */
    @Override
    public void applyScreen() {
        if (nightOverlay == null) return;
        boolean night = Prefs.night(this) && !peeking;
        float b = Prefs.brightness(this);
        if (saverOn) b = Math.min(b, 20f);   // the screensaver is dimmer, kinder to the AMOLED screen (12% looked black)
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = night ? 0.01f : Math.max(0.01f, b / 100f);
        getWindow().setAttributes(lp);
        nightOverlay.setVisibility(night ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("wake", false)) wake();
        if (intent.getBooleanExtra("saver", false)) showScreensaver(intent.getBooleanExtra("preview", false));
    }

    /** Set when Home Assistant asked to show the screensaver before the page had loaded. */
    private boolean pendingSaver, pendingPreview;

    /** "Show Screensaver" from Home Assistant or the settings: show it now with the chosen style. */
    @Override
    public void showScreensaver() { showScreensaver(false); }

    /** preview: opened from the settings, and a tap on it goes back there. */
    private void showScreensaver(final boolean preview) {
        h.post(new Runnable() {
            public void run() {
                if (Prefs.night(MainActivity.this)) peekFromNight();
                js("window.roomShowSaver && window.roomShowSaver(" + preview + ")");
            }
        });
    }

    /** Language changed (on the phone or from Home Assistant): load the panel again in the new language. */
    @Override
    public void applyLanguage() {
        reloadPage();
    }

    /** Home Assistant or the phone settings changed what is shown or the screensaver: tell the page. */
    @Override
    public void applyLayout() {
        js("window.roomApplyLayout && window.roomApplyLayout(" + Prefs.layoutJson(this) + ")");
    }

    /** Phone picked up (or wake requested): leave the screensaver and show the panel, also at night. */
    @Override
    public void wake() {
        if (Prefs.night(this)) peekFromNight();
        js("window.roomWake && window.roomWake()");
    }

    private boolean askedMic;

    /** The cry detector is on but may not use the microphone yet: ask once (per screen). */
    private boolean askMicrophone() {
        if (askedMic || !Prefs.cryOn(this) || CryDetector.permitted(this) || Build.VERSION.SDK_INT < 23) return false;
        askedMic = true;
        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 7);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        RoomService s = RoomService.instance;
        if (s != null) s.cryConfigChanged();
    }

    /** The cry detector changed: the panel reads the new state from the bridge. */
    @Override
    public void cryChanged() {
        h.post(new Runnable() { public void run() { askMicrophone(); } });
        js("window.roomCryState && window.roomCryState()");
    }

    /** The sleep sound, volume or timer changed: the panel reads the new state from the bridge. */
    @Override
    public void soundChanged() {
        js("window.roomSoundState && window.roomSoundState()");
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
    public void reloadPage() {
        h.post(new Runnable() { public void run() { loadPanel(); } });
    }

    /** Lets the panel page use the login made in the app (window.RoomApp in panel.html). */
    private final class Bridge {
        private boolean trusted() { return embedded || currentUrl.startsWith(origin); }

        @JavascriptInterface
        public String getConfig() { return trusted() ? Prefs.configJson(MainActivity.this) : "{}"; }

        @JavascriptInterface
        public String getAuth() { return trusted() ? Prefs.auth(MainActivity.this) : ""; }

        @JavascriptInterface
        public void saveAuth(String json) { if (trusted()) Prefs.setAuth(MainActivity.this, json); }

        @JavascriptInterface
        public void logout() {
            if (!trusted()) return;
            Prefs.setAuth(MainActivity.this, "");
            h.post(new Runnable() {
                public void run() {
                    startActivity(new Intent(MainActivity.this, SetupActivity.class));
                    finish();
                }
            });
        }

        @JavascriptInterface
        public void setNight(final boolean on) {
            if (!trusted()) return;
            h.post(new Runnable() {
                public void run() {
                    RoomService s = RoomService.instance;
                    if (s != null) s.setNightLocal(on); else Prefs.setNight(MainActivity.this, on);
                    applyScreen();
                }
            });
        }

        @JavascriptInterface
        public String getLayout() { return trusted() ? Prefs.layoutJson(MainActivity.this) : "{}"; }

        /** Night mode on (bedtime): the panel judges the room's light level by it. */
        @JavascriptInterface
        public boolean isNight() { return Prefs.night(MainActivity.this); }

        @JavascriptInterface
        public void setScreensaver(final boolean on) {
            if (!trusted()) return;
            h.post(new Runnable() {
                public void run() {
                    saverOn = on;
                    applyScreen();
                    RoomService s = RoomService.instance;
                    if (s != null) s.setScreensaverActive(on);
                }
            });
        }

        // ---------------------------------------------------------- sleep sounds (played by the phone itself)
        @JavascriptInterface
        public String getSounds() {
            RoomService s = RoomService.instance;
            if (!trusted() || s == null) return "";
            try { return s.soundState().toString(); } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String getCry() {
            RoomService s = RoomService.instance;
            if (!trusted() || s == null) return "";
            try { return s.cryState().toString(); } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void playSound(final String key) {
            if (!trusted()) return;
            onService(new Runnable() { public void run() { RoomService.instance.playSound(key); } });
        }

        @JavascriptInterface
        public void stopSound() {
            if (!trusted()) return;
            onService(new Runnable() { public void run() { RoomService.instance.stopSound(); } });
        }

        @JavascriptInterface
        public void setSleepTimer(final int minutes) {
            if (!trusted()) return;
            onService(new Runnable() { public void run() { RoomService.instance.setSleepTimer(minutes); } });
        }

        @JavascriptInterface
        public void setVolume(final float v) {
            if (!trusted()) return;
            onService(new Runnable() { public void run() { RoomService.instance.setVolume(v); } });
        }

        private void onService(final Runnable r) {
            h.post(new Runnable() {
                public void run() { if (RoomService.instance != null) r.run(); }
            });
        }

        /** "Create the list" on the vaccines card and the weight and height card: adds a Local To-do list in Home Assistant.
         *  Answers with window.vaxCreated(ok, message, name). */
        @JavascriptInterface
        public void createTodoList(final String name) {
            if (!trusted() || name == null || name.trim().length() == 0) return;
            new Thread(new Runnable() {
                public void run() {
                    String msg = "";
                    boolean ok = false;
                    try { HaAuth.createTodoList(Prefs.origin(Prefs.baseUrl(MainActivity.this)), HaAuth.accessToken(MainActivity.this), name.trim()); ok = true; }
                    catch (HaSetup.NeedAdmin e) { msg = needAdmin(); }
                    catch (HaAuth.AuthException e) { msg = e.getMessage(); }
                    catch (Exception e) { msg = Prefs.tr(MainActivity.this, "تعذّر الاتصال بـ Home Assistant", "Could not reach Home Assistant"); }
                    js("window.vaxCreated && window.vaxCreated(" + ok + "," + JSONObject.quote(msg) + "," + JSONObject.quote(name.trim()) + ")");
                }
            }).start();
        }

        private String needAdmin() {
            return Prefs.tr(MainActivity.this, "يحتاج الإنشاء حساب مدير مرة واحدة: افتح إعدادات التطبيق ← Home Assistant ← إنشاء السجلات",
                    "Creating it needs an admin account once: open the app's settings > Home Assistant > Create the logs");
        }

        /** "Create the log" on the feeding card. Answers with window.vaxCreated(ok, message, "care"). */
        @JavascriptInterface
        public void createCareLog() {
            if (!trusted()) return;
            new Thread(new Runnable() {
                public void run() {
                    String msg = "";
                    boolean ok = false;
                    try {
                        HaSetup.createLog(Prefs.origin(Prefs.baseUrl(MainActivity.this)), HaAuth.accessToken(MainActivity.this));
                        ok = true;
                    } catch (HaSetup.NeedAdmin e) {
                        msg = needAdmin();
                    } catch (HaAuth.AuthException e) {
                        msg = e.getMessage();
                    } catch (Exception e) {
                        msg = Prefs.tr(MainActivity.this, "تعذّر الاتصال بـ Home Assistant", "Could not reach Home Assistant");
                    }
                    js("window.vaxCreated && window.vaxCreated(" + ok + "," + JSONObject.quote(msg) + ",\"care\")");
                }
            }).start();
        }

        @JavascriptInterface
        public void openSettings() {
            if (!trusted()) return;
            startActivity(new Intent(MainActivity.this, LoginActivity.class).putExtra("settings", true));
        }
    }
}
