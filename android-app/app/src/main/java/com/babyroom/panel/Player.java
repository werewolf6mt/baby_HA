package com.babyroom.panel;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import com.babyroom.panel.esphome.Entities;

/**
 * Plays the sleep sounds stored on the phone (generated noise or local files, looped with no
 * network), what Home Assistant sends (play_media URLs), and announcements (TTS) that duck the
 * main sound and then let it continue. A sleep timer fades the sound out and stops it.
 * Live streams that drop are reconnected automatically. All methods run on the main thread.
 */
final class Player implements AudioManager.OnAudioFocusChangeListener {
    interface Listener { void onPlayerChanged(); }

    private static final String TAG = "BabyRoomPlayer";
    private static final float DUCK = 0.2f;

    private final Context ctx;
    private final AudioManager am;
    private final Listener listener;
    private final Handler h = new Handler(Looper.getMainLooper());

    private MediaPlayer main, ann;
    private SoundGen gen;
    private boolean mainPrepared, paused, live, retrying, loopLocal;
    private String mainUrl, lastUrl;
    /** The sleep sound playing now (Sounds key), or null for a URL from Home Assistant. */
    private String soundKey;
    private long timerEnd;          // elapsedRealtime when the sleep timer stops the sound; 0 = off
    private int timerMinutes;
    private float fade = 1f;
    private static final long FADE_MS = 30000;
    private int retries;
    private long startedAt;

    float volume;
    boolean muted;

    Player(Context ctx, float volume, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        this.volume = volume;
        this.listener = listener;
    }

    /** ESPHome media player state. */
    int state() {
        if (ann != null) return Entities.MP_STATE_PLAYING;  // HA shows announcements as "playing"
        if (gen != null) return gen.paused() ? Entities.MP_STATE_PAUSED : Entities.MP_STATE_PLAYING;
        if (main != null || retrying) return paused ? Entities.MP_STATE_PAUSED : Entities.MP_STATE_PLAYING;
        return Entities.MP_STATE_IDLE;
    }

    // ------------------------------------------------------------------ commands
    void playUrl(String url, boolean announce) {
        if (announce) {
            startAnnouncement(url);
        } else {
            releaseAnnouncement();
            stopMain();
            stopGen();
            soundKey = null;
            loopLocal = false;
            retries = 0;
            startMain(url);
        }
        changed();
    }

    /** A sleep sound from the phone itself (no network): generated, or a local file played on a loop. */
    void playSound(Sounds.Sound s) {
        if (s == null) return;
        stopMain();
        stopGen();
        soundKey = s.key;
        Prefs.setLastSound(ctx, s.key);
        fade = timerEnd > 0 ? fade : 1f;
        if (s.generated()) {
            requestFocus();
            gen = new SoundGen(s.kind(), 0f);
            applyVolume();
        } else {
            loopLocal = true;
            retries = 0;
            startMain(s.file.getAbsolutePath());
        }
        changed();
    }

    /** Key of the sleep sound playing (or paused) now, or null. */
    String soundKey() { return state() == Entities.MP_STATE_IDLE ? null : soundKey; }

    void play() {
        if (gen != null && gen.paused()) {
            gen.resume();
            applyVolume();
        } else if (main != null && paused && mainPrepared) {
            main.start();
            paused = false;
        } else if (gen == null && main == null && !retrying) {
            if (!resumeLastSound() && lastUrl != null) {
                retries = 0;
                startMain(lastUrl);
            }
        }
        changed();
    }

    /** Starts the last sleep sound (or white noise the first time). */
    private boolean resumeLastSound() {
        Sounds.Sound s = Sounds.find(ctx, Prefs.lastSound(ctx));
        if (s == null && lastUrl == null) s = Sounds.find(ctx, Sounds.GEN + "white");
        if (s == null) return false;
        playSound(s);
        return true;
    }

    void pause() {
        if (retrying && main == null) {
            // A dropped stream is waiting to reconnect: stop waiting (Play starts a sound again).
            h.removeCallbacks(retryRunnable);
            retrying = false;
            mainUrl = null;
        }
        if (gen != null && !gen.paused()) gen.pause();
        if (main != null && mainPrepared && main.isPlaying()) {
            main.pause();
            paused = true;
        }
        changed();
    }

    // ------------------------------------------------------------------ sleep timer
    /** Stops the sound after this many minutes, fading out over the last 30 s. 0 = timer off. */
    void setTimer(int minutes) {
        h.removeCallbacks(timerTick);
        fade = 1f;
        if (minutes <= 0) {
            timerEnd = 0;
            timerMinutes = 0;
        } else {
            if (state() != Entities.MP_STATE_PLAYING) play();
            timerMinutes = minutes;
            timerEnd = SystemClock.elapsedRealtime() + minutes * 60000L;
            h.postDelayed(timerTick, 1000);
        }
        applyVolume();
        changed();
    }

    /** An announcement (TTS, adhan) is speaking now. */
    boolean announcing() { return ann != null; }

    int timerMinutes() { return timerEnd > 0 ? timerMinutes : 0; }

    /** Minutes left on the sleep timer (rounded up), 0 when it is off. */
    int timerLeft() {
        if (timerEnd <= 0) return 0;
        return (int) Math.max(0, (timerEnd - SystemClock.elapsedRealtime() + 59999) / 60000);
    }

    /** Wall-clock time when the timer ends (for the panel), 0 when off. */
    long timerEndsAt() {
        return timerEnd <= 0 ? 0 : System.currentTimeMillis() + (timerEnd - SystemClock.elapsedRealtime());
    }

    private int lastLeft = -1;
    private final Runnable timerTick = new Runnable() {
        public void run() {
            if (timerEnd <= 0) return;
            long left = timerEnd - SystemClock.elapsedRealtime();
            if (left <= 0) {
                timerEnd = 0;
                timerMinutes = 0;
                fade = 1f;
                stopSoundOnly();
                changed();
                return;
            }
            if (left < FADE_MS) { fade = left / (float) FADE_MS; applyVolume(); }
            int l = timerLeft();
            if (l != lastLeft) { lastLeft = l; changed(); }
            h.postDelayed(this, left < FADE_MS + 2000 ? 250 : 5000);
        }
    };

    void toggle() {
        if (state() == Entities.MP_STATE_PLAYING) pause(); else play();
    }

    void stop() {
        releaseAnnouncement();
        stopSoundOnly();
        h.removeCallbacks(timerTick);
        timerEnd = 0;
        timerMinutes = 0;
        fade = 1f;
        changed();
    }

    private void stopSoundOnly() {
        stopMain();
        stopGen();
    }

    private void stopGen() {
        if (gen != null) gen.release();
        gen = null;
    }

    void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        applyVolume();
        changed();
    }

    void setMuted(boolean m) {
        muted = m;
        applyVolume();
        changed();
    }

    void release() {
        stop();
        am.abandonAudioFocus(this);
    }

    // ------------------------------------------------------------------ main stream
    private void startMain(final String url) {
        retrying = false;
        mainUrl = url;
        lastUrl = url;
        paused = false;
        mainPrepared = false;
        live = false;
        final MediaPlayer mp = new MediaPlayer();
        main = mp;
        try {
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer p) {
                    if (p != main) return;
                    mainPrepared = true;
                    live = !loopLocal && p.getDuration() <= 0;
                    if (loopLocal) p.setLooping(true);
                    requestFocus();
                    applyVolume();
                    p.start();
                    startedAt = SystemClock.elapsedRealtime();
                    changed();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer p) {
                    if (p != main) return;
                    if (live) retryLater(); else { releaseMain(); changed(); }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int what, int extra) {
                    if (p != main) return true;
                    Log.w(TAG, "error " + what + "/" + extra + " for " + mainUrl);
                    if (live || retries < 2) retryLater(); else { releaseMain(); changed(); }
                    return true;
                }
            });
            mp.setDataSource(url);
            mp.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "cannot play " + url, e);
            releaseMain();
        }
    }

    private final Runnable retryRunnable = new Runnable() {
        public void run() {
            if (retrying && mainUrl != null) startMain(mainUrl);
        }
    };

    /** Reconnect a dropped stream: 3 s, 6 s, ... up to 60 s; gives up after 30 tries in a row. */
    private void retryLater() {
        String url = mainUrl;
        if (SystemClock.elapsedRealtime() - startedAt > 120000) retries = 0;  // it played fine for a while
        releaseMainPlayerOnly();
        if (url == null || ++retries > 30) {
            mainUrl = null;
            retrying = false;
            changed();
            return;
        }
        mainUrl = url;
        retrying = true;
        h.removeCallbacks(retryRunnable);
        h.postDelayed(retryRunnable, Math.min(60000, 3000L * retries));
        changed();
    }

    private void stopMain() {
        h.removeCallbacks(retryRunnable);
        retrying = false;
        mainUrl = null;
        releaseMain();
    }

    private void releaseMain() {
        mainUrl = null;
        retrying = false;
        releaseMainPlayerOnly();
    }

    private void releaseMainPlayerOnly() {
        if (main != null) {
            try { main.reset(); } catch (Exception ignored) {}
            try { main.release(); } catch (Exception ignored) {}
        }
        main = null;
        mainPrepared = false;
        paused = false;
    }

    // ------------------------------------------------------------------ announcements (TTS)
    private void startAnnouncement(String url) {
        releaseAnnouncement();
        final MediaPlayer mp = new MediaPlayer();
        ann = mp;
        try {
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer p) {
                    if (p != ann) return;
                    requestFocus();
                    applyVolume();
                    p.start();
                }
            });
            MediaPlayer.OnCompletionListener done = new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer p) {
                    if (p != ann) return;
                    releaseAnnouncement();
                    applyVolume();
                    changed();
                }
            };
            mp.setOnCompletionListener(done);
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int what, int extra) {
                    if (p == ann) { releaseAnnouncement(); applyVolume(); changed(); }
                    return true;
                }
            });
            mp.setDataSource(url);
            mp.prepareAsync();
            applyVolume();  // duck the main stream right away
        } catch (Exception e) {
            Log.w(TAG, "cannot announce " + url, e);
            releaseAnnouncement();
        }
    }

    private void releaseAnnouncement() {
        if (ann != null) {
            try { ann.reset(); } catch (Exception ignored) {}
            try { ann.release(); } catch (Exception ignored) {}
        }
        ann = null;
    }

    // ------------------------------------------------------------------ helpers
    /** Perceptual curve: HA volume 0.3 -> gain 0.09. The phone's media volume is kept at maximum. */
    private float gain() { return muted ? 0f : volume * volume * fade; }

    private void applyVolume() {
        float g = gain();
        if (gen != null) gen.setGain(ann != null ? g * DUCK : g);
        if (main != null && mainPrepared) {
            float mg = ann != null ? g * DUCK : g;
            try { main.setVolume(mg, mg); } catch (Exception ignored) {}
        }
        if (ann != null) {
            try { ann.setVolume(g, g); } catch (Exception ignored) {}
        }
    }

    private void requestFocus() {
        am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }

    @Override
    public void onAudioFocusChange(int focusChange) {
        // This device exists to play sound: ignore focus loss from other apps.
    }

    private void changed() { listener.onPlayerChanged(); }
}
