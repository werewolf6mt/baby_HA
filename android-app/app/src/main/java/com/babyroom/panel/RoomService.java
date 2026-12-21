package com.babyroom.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import com.babyroom.panel.esphome.Entities;
import com.babyroom.panel.esphome.Noise;
import com.babyroom.panel.esphome.EspApiServer;

import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * Foreground service that keeps running with the screen off: the ESPHome API server (port 6053),
 * mDNS announcement so Home Assistant discovers the phone, the media player and the phone sensors.
 */
public class RoomService extends Service implements EspApiServer.Handler, Player.Listener {
    private static final String TAG = "BabyRoom";

    /** Implemented by MainActivity to apply screen commands from Home Assistant. */
    interface Ui {
        void applyScreen();
        void reloadPage();
        void applyLayout();
        void wake();
        void applyKiosk();
        void applyLanguage();
        void showScreensaver();
        /** The sleep sound, the volume or the sleep timer changed. */
        void soundChanged();
        /** The cry detector's state changed. */
        void cryChanged();
    }

    static volatile RoomService instance;
    static volatile Ui ui;

    private final Handler h = new Handler(Looper.getMainLooper());
    private EspApiServer server;
    private Player player;
    private NsdManager nsd;
    private NsdManager.RegistrationListener nsdListener;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    final Entities.MediaPlayer speaker = new Entities.MediaPlayer(1, "speaker", "Speaker", "mdi:speaker");
    final Entities.Number brightness = new Entities.Number(2, "screen_brightness", "Screen Brightness",
            "mdi:brightness-6", 0, 100, 1, "%");
    final Entities.Switch night = new Entities.Switch(3, "night_mode", "Night Mode", "mdi:weather-night");
    final Entities.Button reload = new Entities.Button(4, "reload_panel", "Reload Panel", "mdi:refresh");
    final Entities.Sensor battery = new Entities.Sensor(5, "battery", "Battery", "mdi:battery", "%", 0, "battery");
    final Entities.Sensor batteryTemp = new Entities.Sensor(6, "battery_temperature", "Battery Temperature",
            "mdi:thermometer", "°C", 1, "temperature");
    final Entities.Sensor wifi = new Entities.Sensor(7, "wifi_signal", "WiFi Signal", "mdi:wifi", "dBm", 0,
            "signal_strength");

    // What the panel shows, the screensaver and pick-up wake — controllable from Home Assistant.
    final Entities.Switch[] show = new Entities.Switch[Prefs.ELEMENTS.length];
    final Entities.Switch saver = new Entities.Switch(20, "screensaver", "Screensaver", "mdi:monitor-shimmer");
    final Entities.Number saverMinutes = new Entities.Number(21, "screensaver_timeout", "Screensaver Timeout",
            "mdi:timer-outline", 1, 30, 1, "min");
    final Entities.Switch pickup = new Entities.Switch(22, "wake_on_pickup", "Wake On Pick-up", "mdi:gesture-tap-hold");
    final Entities.BinarySensor pickedUp = new Entities.BinarySensor(23, "picked_up", "Picked Up", "mdi:cellphone-arrow-down", "moving");
    final Entities.BinarySensor saverActive = new Entities.BinarySensor(24, "screensaver_active", "Screensaver Active",
            "mdi:monitor-shimmer", "");
    final Entities.Switch kioskLock = new Entities.Switch(25, "kiosk_lock", "Kiosk Lock", "mdi:lock");
    final Entities.Select saverStyle = new Entities.Select(26, "screensaver_style", "Screensaver Style",
            "mdi:palette", Prefs.SAVER_NAMES_EN);
    final Entities.Select language = new Entities.Select(27, "language", "Language", "mdi:translate", Lang.NAMES);
    final Entities.Button saverPreview = new Entities.Button(28, "show_screensaver", "Show Screensaver", "mdi:monitor-eye");
    final Entities.Select soundSel = new Entities.Select(30, "sleep_sound", "Sleep Sound", "mdi:music-note", new String[0]);
    final Entities.Select timerSel = new Entities.Select(31, "sleep_timer", "Sleep Timer", "mdi:timer-sand", Prefs.TIMER_OPTIONS);
    final Entities.Sensor timerLeft = new Entities.Sensor(32, "sleep_timer_remaining", "Sleep Timer Remaining",
            "mdi:timer-outline", "min", 0, "");
    // Cry detector: 33-37
    final Entities.BinarySensor crying = new Entities.BinarySensor(33, "crying", "Crying", "mdi:emoticon-cry-outline", "sound");
    final Entities.Sensor soundLevel = new Entities.Sensor(34, "sound_level", "Sound Level", "mdi:waveform", "dB", 0, "");
    final Entities.Switch cryDetect = new Entities.Switch(35, "cry_detection", "Cry Detection", "mdi:ear-hearing");
    final Entities.Number crySens = new Entities.Number(36, "cry_sensitivity", "Cry Sensitivity", "mdi:tune-vertical", 1, 10, 1, "");
    final Entities.Switch autoSoothe = new Entities.Switch(37, "auto_soothe", "Auto Soothe", "mdi:hand-heart");
    private CryDetector cry;
    private boolean micBlocked;
    private long lastLevelPublish;
    final Entities.Select themeSel = new Entities.Select(29, "theme", "Theme", "mdi:palette-swatch", Prefs.THEME_NAMES_EN);
    private EspApiServer.DeviceInfo devInfo;
    private WebSettingsServer web;
    private PickupDetector detector;

    static void start(Context c) {
        Intent i = new Intent(c, RoomService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void restart(Context c) {
        c.stopService(new Intent(c, RoomService.class));
        start(c);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        startForeground(1, buildNotification());

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "babyroom:service");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "babyroom:wifi");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();

        // Home Assistant controls the level; keep the phone's media volume at maximum.
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);

        player = new Player(this, Prefs.volume(this), this);
        speaker.volume = player.volume;
        brightness.value = Prefs.brightness(this);
        night.on = Prefs.night(this);
        battery.category = Entities.CATEGORY_DIAGNOSTIC;
        batteryTemp.category = Entities.CATEGORY_DIAGNOSTIC;
        wifi.category = Entities.CATEGORY_DIAGNOSTIC;
        reload.category = Entities.CATEGORY_CONFIG;
        brightness.category = Entities.CATEGORY_CONFIG;
        for (int i = 0; i < show.length; i++) {
            // keys 10–19, then 38 and up (20–37 are taken by the screensaver and other entities)
            show[i] = new Entities.Switch(i < 10 ? 10 + i : 28 + i, "show_" + Prefs.ELEMENTS[i], Prefs.ELEMENT_NAMES_EN[i], "mdi:eye");
            show[i].category = Entities.CATEGORY_CONFIG;
            show[i].on = Prefs.shown(this, Prefs.ELEMENTS[i]);
        }
        saver.on = Prefs.saver(this);
        saverMinutes.value = Prefs.saverMinutes(this);
        pickup.on = Prefs.wakeOnPickup(this);
        saver.category = Entities.CATEGORY_CONFIG;
        saverMinutes.category = Entities.CATEGORY_CONFIG;
        pickup.category = Entities.CATEGORY_CONFIG;
        kioskLock.category = Entities.CATEGORY_CONFIG;
        kioskLock.on = Prefs.kiosk(this) && Kiosk.isOwner(this);
        saverStyle.category = Entities.CATEGORY_CONFIG;
        language.category = Entities.CATEGORY_CONFIG;
        saverStyle.state = Prefs.SAVER_NAMES_EN[Prefs.saverIndex(Prefs.saverStyle(this))];
        language.state = Lang.NAMES[Prefs.index(Lang.CODES, Prefs.lang(this))];
        themeSel.category = Entities.CATEGORY_CONFIG;
        themeSel.state = Prefs.THEME_NAMES_EN[Prefs.themeIndex(this)];

        String friendly = Prefs.deviceName(this);
        EspApiServer.DeviceInfo info = new EspApiServer.DeviceInfo();
        info.name = Prefs.slug(friendly);
        info.friendlyName = friendly;
        info.macAddress = macAddress();
        info.model = Build.MODEL;
        info.manufacturer = Build.MANUFACTURER;
        info.compilationTime = new SimpleDateFormat("MMM dd yyyy, HH:mm:ss", Locale.US).format(new Date(BuildConfig.BUILD_TIME));

        server = new EspApiServer(info, this);
        server.add(speaker);
        server.add(brightness);
        server.add(night);
        server.add(reload);
        server.add(battery);
        server.add(batteryTemp);
        server.add(wifi);
        server.add(saver);
        server.add(saverMinutes);
        server.add(pickup);
        server.add(pickedUp);
        server.add(saverActive);
        server.add(kioskLock);
        server.add(saverStyle);
        server.add(language);
        server.add(saverPreview);
        server.add(themeSel);
        soundSel.options = Sounds.names(this);
        server.add(soundSel);
        server.add(timerSel);
        server.add(timerLeft);
        cryDetect.on = Prefs.cryOn(this);
        crySens.value = Prefs.crySensitivity(this);
        autoSoothe.on = Prefs.autoSoothe(this);
        cryDetect.category = Entities.CATEGORY_CONFIG;
        crySens.category = Entities.CATEGORY_CONFIG;
        autoSoothe.category = Entities.CATEGORY_CONFIG;
        server.add(crying);
        server.add(soundLevel);
        server.add(cryDetect);
        server.add(crySens);
        server.add(autoSoothe);
        server.setKey(Prefs.encryption(this) ? Noise.decodeKey(Prefs.apiKey(this)) : null);
        devInfo = info;
        startWeb();
        for (Entities.Switch sw : show) server.add(sw);

        final EspApiServer s = server;
        final EspApiServer.DeviceInfo fInfo = info;
        new Thread(new Runnable() {
            public void run() {
                // 6053 is ESPHome's port; if another app already uses it, take the next free one.
                // The port is announced over mDNS, so Home Assistant still finds the phone by itself.
                for (int i = 0; i < 10; i++) {
                    for (int p = Prefs.API_PORT; p < Prefs.API_PORT + 8; p++) {
                        if (destroyed) return;
                        try {
                            s.start(p);
                            if (destroyed) { s.stop(); return; }   // the service ended while the port was opening
                            port = p;
                            log("ESPHome API on port " + p);
                            h.post(new Runnable() { public void run() { registerMdns(fInfo); } });
                            return;
                        } catch (Exception e) {
                            log("cannot open port " + p + ": " + e);
                        }
                    }
                    try { Thread.sleep(3000); } catch (InterruptedException ignored) { return; }
                }
            }
        }, "esphome-start").start();

        h.post(sensorPoll);

        detector = new PickupDetector(this, new PickupDetector.Listener() {
            public void onPickedUp() { onPhonePickedUp(); }
        });
        detector.start();
        cryConfigChanged();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    private volatile boolean destroyed;

    @Override
    public void onDestroy() {
        destroyed = true;
        h.removeCallbacksAndMessages(null);
        if (detector != null) detector.stop();
        if (cry != null) cry.stop();
        if (nsd != null && nsdListener != null) {
            try { nsd.unregisterService(nsdListener); } catch (Exception ignored) {}
        }
        if (server != null) server.stop();
        if (web != null) web.stop();
        if (player != null) player.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /** The port the ESPHome API listens on (6053, or the next free one). 0 until it is open. */
    volatile int port;

    int clientCount() { return server == null ? 0 : server.clientCount(); }

    // ------------------------------------------------------------------ ESPHome commands (network threads)
    @Override
    public void onMediaPlayerCommand(final Entities.MediaPlayer e, final Integer cmd, final Float vol,
                                     final String url, final Boolean announce) {
        h.post(new Runnable() {
            public void run() {
                if (vol != null) {
                    player.setVolume(vol);
                    Prefs.setVolume(RoomService.this, player.volume);
                }
                if (url != null && url.length() > 0) {
                    player.playUrl(url, announce != null && announce);
                }
                if (cmd != null) {
                    switch (cmd) {
                        case Entities.CMD_PLAY: player.play(); break;
                        case Entities.CMD_PAUSE: player.pause(); break;
                        case Entities.CMD_STOP: player.stop(); break;
                        case Entities.CMD_MUTE: player.setMuted(true); break;
                        case Entities.CMD_UNMUTE: player.setMuted(false); break;
                        case Entities.CMD_TOGGLE: player.toggle(); break;
                        case Entities.CMD_VOLUME_UP: player.setVolume(player.volume + 0.05f); break;
                        case Entities.CMD_VOLUME_DOWN: player.setVolume(player.volume - 0.05f); break;
                        default: break;
                    }
                    Prefs.setVolume(RoomService.this, player.volume);
                }
                onPlayerChanged();
            }
        });
    }

    @Override
    public void onNumberCommand(final Entities.Number e, final float value) {
        h.post(new Runnable() {
            public void run() {
                e.value = Math.max(e.min, Math.min(e.max, value));
                if (e == crySens) {
                    e.value = Math.round(e.value);
                    Prefs.setCrySensitivity(RoomService.this, (int) e.value);
                    server.publish(e);
                    cryConfigChanged();
                    return;
                }
                if (e == saverMinutes) Prefs.setSaverMinutes(RoomService.this, e.value);
                else Prefs.setBrightness(RoomService.this, e.value);
                server.publish(e);
                Ui u = ui;
                if (u == null) return;
                if (e == saverMinutes) u.applyLayout(); else u.applyScreen();
            }
        });
    }

    @Override
    public void onSwitchCommand(final Entities.Switch e, final boolean on) {
        h.post(new Runnable() {
            public void run() {
                e.on = on;
                boolean layout = true;
                if (e == cryDetect || e == autoSoothe) {
                    if (e == cryDetect) Prefs.setCryOn(RoomService.this, on); else Prefs.setAutoSoothe(RoomService.this, on);
                    server.publish(e);
                    cryConfigChanged();
                    return;
                }
                if (e == night) { Prefs.setNight(RoomService.this, on); layout = false; }
                else if (e == saver) Prefs.setSaver(RoomService.this, on);
                else if (e == pickup) Prefs.setWakeOnPickup(RoomService.this, on);
                else if (e == kioskLock) {
                    // From Home Assistant: the way back in if the PIN is forgotten.
                    boolean owner = Kiosk.isOwner(RoomService.this);
                    Prefs.setKiosk(RoomService.this, on);
                    if (on) Prefs.setTempUnlockUntil(RoomService.this, 0);
                    else Prefs.setPinBypass(RoomService.this, true);   // forgotten password: settings open once without it
                    e.on = on && owner;
                    server.publish(e);
                    Ui u = ui;
                    if (u != null) u.applyKiosk();
                    return;
                }
                else for (int i = 0; i < show.length; i++) if (show[i] == e) Prefs.setShown(RoomService.this, Prefs.ELEMENTS[i], on);
                server.publish(e);
                Ui u = ui;
                if (u == null) return;
                if (layout) u.applyLayout(); else u.applyScreen();
            }
        });
    }

    @Override
    public void onButtonPress(final Entities.Button e) {
        h.post(new Runnable() {
            public void run() {
                Ui u = ui;
                if (e == saverPreview) {
                    if (u != null) u.showScreensaver();
                    else bringPanelUp(true);
                } else if (u != null) u.reloadPage();
            }
        });
    }

    @Override
    public void onSelectCommand(final Entities.Select e, final String option) {
        h.post(new Runnable() {
            public void run() {
                e.state = option;
                server.publish(e);
                Ui u = ui;
                if (e == soundSel) {
                    Sounds.Sound snd = Sounds.byName(RoomService.this, option);
                    if (snd != null) player.playSound(snd);
                    return;
                } else if (e == timerSel) {
                    int i = Prefs.index(Prefs.TIMER_OPTIONS, option);
                    if (i >= 0) player.setTimer(Prefs.TIMER_MINUTES[i]);
                    return;
                } else if (e == saverStyle) {
                    for (int i = 0; i < Prefs.SAVER_NAMES_EN.length; i++) {
                        if (Prefs.SAVER_NAMES_EN[i].equals(option)) Prefs.setSaverStyle(RoomService.this, Prefs.SAVER_STYLES[i]);
                    }
                    if (u != null) u.applyLayout();
                } else if (e == themeSel) {
                    int i = Prefs.index(Prefs.THEME_NAMES_EN, option);
                    if (i >= 0) Prefs.setTheme(RoomService.this, Prefs.THEMES[i]);
                    if (u != null) u.applyLayout();
                } else if (e == language) {
                    int i = Prefs.index(Lang.NAMES, option);
                    if (i >= 0) Prefs.setLang(RoomService.this, Lang.CODES[i]);
                    updateNotification();
                    soundsChanged();
                    if (u != null) u.applyLanguage();
                }
            }
        });
    }

    /** Turns the screen on and opens the panel (used when HA asks for something while the app is in the back). */
    private void bringPanelUp(boolean showSaver) {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (showSaver) i.putExtra("saver", true);
        try { startActivity(i); } catch (Exception ex) { log("cannot open panel: " + ex); }
    }

    void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, buildNotification());
    }

    @Override
    public void log(String msg) { Log.i(TAG, msg); }

    @Override
    public void onPlayerChanged() {
        speaker.state = player.state();
        speaker.volume = player.volume;
        speaker.muted = player.muted;
        Sounds.Sound cur = Sounds.find(this, player.soundKey());
        if (cur != null) soundSel.state = cur.name;
        int tm = player.timerMinutes();
        timerSel.state = Prefs.TIMER_OPTIONS[0];
        for (int i = 0; i < Prefs.TIMER_MINUTES.length; i++) if (Prefs.TIMER_MINUTES[i] == tm) timerSel.state = Prefs.TIMER_OPTIONS[i];
        timerLeft.value = player.timerLeft();
        updateCryPause(true);
        if (server != null) {
            server.publish(speaker);
            server.publish(soundSel);
            server.publish(timerSel);
            server.publish(timerLeft);
        }
        Ui u = ui;
        if (u != null) u.soundChanged();
    }

    // ------------------------------------------------------------------ sleep sounds (panel, web page)
    /** {"sounds":[…],"playing":key|null,"state":"playing|paused|idle","volume":0.3,"timer":min,"timerEnds":ms} */
    org.json.JSONObject soundState() throws Exception {
        int st = player.state();
        return new org.json.JSONObject()
                .put("sounds", Sounds.json(this))
                .put("playing", player.soundKey() == null ? org.json.JSONObject.NULL : player.soundKey())
                .put("state", st == Entities.MP_STATE_PLAYING ? "playing" : st == Entities.MP_STATE_PAUSED ? "paused" : "idle")
                .put("volume", player.volume)
                .put("timer", player.timerMinutes())
                .put("timerEnds", player.timerEndsAt());
    }

    /** All on the main thread. */
    void playSound(String key) {
        Sounds.Sound s = Sounds.find(this, key);
        if (s != null) player.playSound(s);
    }

    void stopSound() { player.stop(); }

    void setSleepTimer(int minutes) { player.setTimer(minutes); }

    void setVolume(float v) {
        player.setVolume(v);
        Prefs.setVolume(this, player.volume);
        onPlayerChanged();
    }

    // ------------------------------------------------------------------ cry detector
    /** Starts or stops listening after a setting changed (or the microphone permission was given). */
    void cryConfigChanged() {
        cryDetect.on = Prefs.cryOn(this);
        crySens.value = Prefs.crySensitivity(this);
        autoSoothe.on = Prefs.autoSoothe(this);
        boolean want = cryDetect.on && CryDetector.permitted(this);
        if (want && cry == null) {
            cry = new CryDetector(new CryDetector.Listener() {
                public void onCrying(boolean c) { setCrying(c); }
                public void onLevel(float db) {
                    soundLevel.missing = false;
                    long now = System.currentTimeMillis();
                    if (Math.abs(db - soundLevel.value) >= 1 || now - lastLevelPublish > 60000) {
                        soundLevel.value = Math.round(db);
                        lastLevelPublish = now;
                        if (server != null) server.publish(soundLevel);
                        Ui u = ui;
                        if (u != null) u.cryChanged();
                    }
                }
                public void onMicBlocked(boolean b) {
                    micBlocked = b;
                    log(b ? "microphone gives only silence" : "microphone works again");
                    if (b) { soundLevel.missing = true; if (server != null) server.publish(soundLevel); }
                    Ui u = ui;
                    if (u != null) u.cryChanged();
                }
            });
        }
        if (cry != null) {
            cry.an.sensitivity = (int) crySens.value;
            updateCryPause(false);
            if (want) cry.start();
            else {
                cry.stop();
                cry = null;
                micBlocked = false;
                setCrying(false);
                soundLevel.missing = true;
            }
        } else {
            soundLevel.missing = true;
        }
        if (server != null) {
            server.publish(cryDetect);
            server.publish(crySens);
            server.publish(autoSoothe);
            server.publish(soundLevel);
        }
        Ui u = ui;
        if (u != null) u.cryChanged();
    }

    /** The screen came back: if Android had muted the microphone for us, listen again. */
    void cryResume() {
        if (cry != null && micBlocked) {
            cry.stop();
            cry = null;
            micBlocked = false;
        }
        cryConfigChanged();
    }

    /**
     * Pitched sounds from the phone itself (music files, the heartbeat, Home Assistant media,
     * announcements) would sound like crying, so the detector waits while they play. Noise-like
     * sounds (white/pink noise, the vacuum cleaner, shushing, waves, rain, water) are fine.
     */
    private void updateCryPause(boolean changed) {
        if (cry == null) return;
        int st = player.state();
        String key = player.soundKey();
        boolean playing = st != Entities.MP_STATE_IDLE;
        boolean noiseLike = key != null && (key.startsWith(Sounds.APP)
                || (key.startsWith(Sounds.GEN) && !key.equals(Sounds.GEN + "heart")));
        boolean pause = player.announcing() || (playing && !noiseLike);
        // the waves recording has gull-like pitched stretches: a cry must stand clearly above it
        cry.an.strict = playing && (Sounds.APP + "tide.ogg").equals(key);
        if (pause != cry.an.paused) {
            cry.an.paused = pause;
            if (pause) setCrying(false);
            Ui u = ui;
            if (u != null) u.cryChanged();
        }
        if (changed) cry.an.ignoreFrames = 30;   // 3 s: a sound just started, stopped or changed volume
    }

    private void setCrying(boolean c) {
        if (crying.on == c) return;
        crying.on = c;
        log(c ? "crying detected" : "crying stopped");
        if (server != null) server.publish(crying);
        if (c && autoSoothe.on && player.state() == Entities.MP_STATE_IDLE) {
            player.setTimer(30);   // plays the last sleep sound, then fades out after 30 minutes
            onPlayerChanged();
        }
        Ui u = ui;
        if (u != null) u.cryChanged();
    }

    /** {"on","sensitivity","soothe","permitted","listening","paused","blocked","crying","level"} */
    org.json.JSONObject cryState() throws Exception {
        return new org.json.JSONObject()
                .put("on", cryDetect.on)
                .put("sensitivity", (int) crySens.value)
                .put("soothe", autoSoothe.on)
                .put("permitted", CryDetector.permitted(this))
                .put("listening", cry != null && cry.running())
                .put("paused", cry != null && cry.an.paused)
                .put("blocked", micBlocked)
                .put("crying", crying.on)
                .put("level", soundLevel.missing ? org.json.JSONObject.NULL : (Object) soundLevel.value);
    }

    /** Files were added or removed (or the language changed): refresh the Home Assistant select. */
    void soundsChanged() {
        String[] names = Sounds.names(this);
        if (!java.util.Arrays.equals(names, soundSel.options)) {
            soundSel.options = names;
            if (server != null) server.reconnectAll();
        }
        onPlayerChanged();
    }

    /** Local changes from the screen (e.g. the night-mode corner) are reported back to HA. */
    void setNightLocal(boolean on) {
        night.on = on;
        Prefs.setNight(this, on);
        server.publish(night);
    }

    /** Settings changed on the phone itself: report them back to Home Assistant. */
    void publishLayout() {
        for (int i = 0; i < show.length; i++) {
            show[i].on = Prefs.shown(this, Prefs.ELEMENTS[i]);
            server.publish(show[i]);
        }
        saver.on = Prefs.saver(this);
        saverMinutes.value = Prefs.saverMinutes(this);
        pickup.on = Prefs.wakeOnPickup(this);
        server.publish(saver);
        server.publish(saverMinutes);
        server.publish(pickup);
        kioskLock.on = Prefs.kiosk(this) && Kiosk.isOwner(this);
        server.publish(kioskLock);
        saverStyle.state = Prefs.SAVER_NAMES_EN[Prefs.saverIndex(Prefs.saverStyle(this))];
        language.state = Lang.NAMES[Prefs.index(Lang.CODES, Prefs.lang(this))];
        server.publish(saverStyle);
        server.publish(language);
        themeSel.state = Prefs.THEME_NAMES_EN[Prefs.themeIndex(this)];
        server.publish(themeSel);
    }

    // ------------------------------------------------------------------ encryption
    /** Home Assistant set a new key (ESPHome "set encryption key"): keep it and announce encryption. */
    @Override
    public boolean onEncryptionKey(byte[] key) {
        final String b64 = Noise.Base64.encode(key);
        Prefs.setApiKey(this, b64);
        Prefs.setEncryption(this, true);
        log("Home Assistant set a new encryption key");
        h.post(new Runnable() { public void run() { reRegisterMdns(); } });
        return true;
    }

    /** The key or the on/off switch changed on the phone: apply it (clients reconnect) and announce it. */
    void applyEncryption() {
        if (server == null) return;
        server.setKey(Prefs.encryption(this) ? Noise.decodeKey(Prefs.apiKey(this)) : null);
        reRegisterMdns();
    }

    private void reRegisterMdns() {
        if (nsd != null && nsdListener != null) {
            try { nsd.unregisterService(nsdListener); } catch (Exception ignored) {}
            nsdListener = null;
        }
        if (devInfo != null && port != 0) registerMdns(devInfo);
    }

    // ------------------------------------------------------------------ web settings page
    void startWeb() {
        if (web != null) { web.stop(); web = null; }
        if (!Prefs.webEnabled(this)) return;
        web = new WebSettingsServer(this);
        web.start();
    }

    int webPort() { return web == null ? 0 : web.port; }

    void setScreensaverActive(boolean on) {
        if (saverActive.on == on) return;
        saverActive.on = on;
        server.publish(saverActive);
    }

    // ------------------------------------------------------------------ pick-up
    private final Runnable pickedUpOff = new Runnable() {
        public void run() { pickedUp.on = false; server.publish(pickedUp); }
    };

    private void onPhonePickedUp() {
        pickedUp.on = true;
        server.publish(pickedUp);
        h.removeCallbacks(pickedUpOff);
        h.postDelayed(pickedUpOff, 5000);
        if (!Prefs.wakeOnPickup(this)) return;

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean screenOn = Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : pm.isScreenOn();
        Ui u = ui;
        if (u != null && screenOn) { u.wake(); return; }
        // Screen off or another app in front: turn the screen on and bring the panel back.
        try {
            @SuppressWarnings("deprecation")
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "babyroom:pickup");
            wl.acquire(3000);
        } catch (Exception ignored) {}
        startActivity(new Intent(this, MainActivity.class).putExtra("wake", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    // ------------------------------------------------------------------ sensors
    private final Runnable sensorPoll = new Runnable() {
        public void run() {
            try {
                Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (b != null) {
                    int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    int temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                    if (level >= 0 && scale > 0) { battery.value = 100f * level / scale; battery.missing = false; }
                    if (temp != Integer.MIN_VALUE) { batteryTemp.value = temp / 10f; batteryTemp.missing = false; }
                }
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                int rssi = wm.getConnectionInfo().getRssi();
                if (rssi > -127 && rssi < 0) { wifi.value = rssi; wifi.missing = false; }
                server.publish(battery);
                server.publish(batteryTemp);
                server.publish(wifi);
                // Files copied into the sounds folder over USB: update the Home Assistant list.
                String[] names = Sounds.names(RoomService.this);
                if (!java.util.Arrays.equals(names, soundSel.options)) soundsChanged();
                // A temporary exit from the kiosk lock has ended: bring the panel back (it re-locks itself).
                long until = Prefs.tempUnlockUntil(RoomService.this);
                if (until > 0 && System.currentTimeMillis() > until) {
                    Prefs.setTempUnlockUntil(RoomService.this, 0);
                    if (Kiosk.isOwner(RoomService.this) && Prefs.kiosk(RoomService.this)) {
                        startActivity(new Intent(RoomService.this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    }
                }
            } catch (Exception e) {
                log("sensor poll: " + e);
            }
            nightClock();
            h.postDelayed(this, 60000);
        }
    };

    /** Turns night mode on and off at the chosen times. Only at the change, so it can still be switched by hand in between. */
    void nightClock() {
        android.content.SharedPreferences p = Prefs.sp(this);
        boolean known = p.contains("night_last");
        if (!Prefs.nightAuto(this)) {
            if (known) p.edit().remove("night_last").apply();
            return;
        }
        java.util.Calendar c = java.util.Calendar.getInstance();
        boolean in = Prefs.within(c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE), Prefs.nightFrom(this), Prefs.nightTo(this));
        if (known && p.getBoolean("night_last", false) == in) return;
        p.edit().putBoolean("night_last", in).apply();
        if (in || known) onSwitchCommand(night, in);
    }

    // ------------------------------------------------------------------ discovery
    private void registerMdns(EspApiServer.DeviceInfo info) {
        try {
            nsd = (NsdManager) getSystemService(NSD_SERVICE);
            NsdServiceInfo si = new NsdServiceInfo();
            si.setServiceName(info.name);
            si.setServiceType("_esphomelib._tcp");
            si.setPort(port);
            si.setAttribute("mac", info.macAddress.replace(":", "").toLowerCase(Locale.ROOT));
            si.setAttribute("version", info.esphomeVersion);
            si.setAttribute("friendly_name", info.friendlyName);
            si.setAttribute("platform", "Android");
            si.setAttribute("board", Build.MODEL);
            si.setAttribute("network", "wifi");
            // Tells Home Assistant to ask for the key when encryption is on.
            if (Prefs.encryption(this)) si.setAttribute("api_encryption", "Noise_NNpsk0_25519_ChaChaPoly_SHA256");
            else si.setAttribute("api_encryption_supported", "Noise_NNpsk0_25519_ChaChaPoly_SHA256");
            nsdListener = new NsdManager.RegistrationListener() {
                public void onRegistrationFailed(NsdServiceInfo s, int err) { log("mDNS failed " + err); }
                public void onUnregistrationFailed(NsdServiceInfo s, int err) {}
                public void onServiceRegistered(NsdServiceInfo s) { log("mDNS registered " + s.getServiceName()); }
                public void onServiceUnregistered(NsdServiceInfo s) {}
            };
            nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception e) {
            log("mDNS error: " + e);
        }
    }

    /** Wi-Fi MAC (Home Assistant uses it as the device's unique id); a stable random one if hidden. */
    private String macAddress() {
        String stored = Prefs.storedMac(this);
        if (stored.length() > 0) return stored;
        String mac = null;
        try {
            NetworkInterface ni = NetworkInterface.getByName("wlan0");
            byte[] hw = ni == null ? null : ni.getHardwareAddress();
            if (hw != null && hw.length == 6) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 6; i++) sb.append(i == 0 ? "" : ":").append(String.format("%02X", hw[i]));
                mac = sb.toString();
            }
        } catch (Exception ignored) {}
        if (mac == null || mac.equals("02:00:00:00:00:00")) {
            Random r = new Random();
            StringBuilder sb = new StringBuilder("02");
            for (int i = 0; i < 5; i++) sb.append(":").append(String.format("%02X", r.nextInt(256)));
            mac = sb.toString();
        }
        Prefs.setStoredMac(this, mac);
        return mac;
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("svc", "Baby's Room", NotificationManager.IMPORTANCE_MIN);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, "svc");
        } else {
            b = new Notification.Builder(this);
            b.setPriority(Notification.PRIORITY_MIN);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(Prefs.tr(this, "غرفة طفلي", "Baby's Room"))
                .setContentText(Prefs.tr(this, "السماعة متصلة بـ Home Assistant (ESPHome)", "Speaker connected to Home Assistant (ESPHome)"))
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
