package com.babyroom.panel;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Arrays;

/**
 * Listens to the room with the phone's microphone and tells when the baby is crying.
 *
 * Privacy: the sound is analysed in memory, 100 ms at a time, and thrown away. Nothing is
 * recorded, saved or sent; only "crying / not crying" and a sound level leave this class.
 *
 * How: a cry is loud (well above the room's usual background) and voiced: it has a clear pitch,
 * about 250-700 Hz, and comes in bursts. Steady sounds such as white noise, rain, fans, waves or
 * shushing have no pitch, so they do not count, even when they are loud.
 */
final class CryDetector {
    private static final String TAG = "BabyRoomCry";
    static final int RATE = 16000;
    static final int FRAME = RATE / 10;   // 100 ms

    interface Listener {
        void onCrying(boolean crying);
        /** Room sound level in dB (relative: 0 = digital silence, about 30 = quiet room). */
        void onLevel(float db);
        /** The microphone gives only silence (another app or Android took it). */
        void onMicBlocked(boolean blocked);
    }

    static boolean permitted(Context c) {
        return Build.VERSION.SDK_INT < 23
                || c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private final Listener listener;
    private final Handler h = new Handler(Looper.getMainLooper());
    final Analyzer an = new Analyzer();
    private volatile boolean running;
    private Thread thread;

    CryDetector(Listener listener) { this.listener = listener; }

    boolean running() { return running; }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(new Runnable() { public void run() { loop(); } }, "cry-detector");
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
    }

    private void loop() {
        AudioRecord rec = null;
        boolean crying = false, blocked = false;
        int silentFrames = 0, levelFrames = 0;
        double levelSum = 0;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int size = Math.max(min, FRAME * 2 * 4);
            int[] sources = {MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.DEFAULT};
            for (int src : sources) {
                try {
                    rec = new AudioRecord(src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                    if (rec.getState() == AudioRecord.STATE_INITIALIZED) break;
                    rec.release();
                } catch (Exception e) {
                    Log.w(TAG, "microphone source " + src, e);
                }
                rec = null;
            }
            if (rec == null) { postBlocked(true); Log.w(TAG, "no microphone"); return; }
            rec.startRecording();
            Log.i(TAG, "listening");
            short[] buf = new short[FRAME];
            while (running) {
                int got = 0;
                while (got < FRAME && running) {
                    int r = rec.read(buf, got, FRAME - got);
                    if (r <= 0) { Thread.sleep(50); break; }
                    got += r;
                }
                if (got < FRAME) continue;
                boolean silent = true;
                for (short s : buf) if (s != 0) { silent = false; break; }
                silentFrames = silent ? silentFrames + 1 : 0;
                boolean nowBlocked = silentFrames > 50;     // 5 s of exact zeros: the mic is muted for us
                if (nowBlocked != blocked) { blocked = nowBlocked; postBlocked(blocked); }
                boolean c = an.feed(buf);
                if (c != crying) { crying = c; postCrying(c); }
                levelSum += an.level; levelFrames++;
                if (levelFrames >= 50) {                     // the level every 5 s
                    postLevel((float) (levelSum / levelFrames));
                    levelSum = 0; levelFrames = 0;
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.w(TAG, "cry detector stopped", e);
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Exception ignored) {}
                rec.release();
            }
            if (crying) postCrying(false);
            Log.i(TAG, "stopped listening");
        }
    }

    private void postBlocked(final boolean b) { h.post(new Runnable() { public void run() { listener.onMicBlocked(b); } }); }
    private void postCrying(final boolean c) { h.post(new Runnable() { public void run() { listener.onCrying(c); } }); }
    private void postLevel(final float db) { h.post(new Runnable() { public void run() { listener.onLevel(db); } }); }

    /** The analysis, sample by sample (plain Java, so it can be checked off the phone). */
    static final class Analyzer {
        /** 1 (only loud, long crying) .. 10 (soft crying too). */
        volatile int sensitivity = 5;
        /** Frames to ignore (the app itself starts or changes a sound). */
        volatile int ignoreFrames;
        /** Not listening for now: the app plays something with a pitch itself (music, heartbeat, speech). */
        volatile boolean paused;
        /** The band level of the last frame, dB. */
        double level;
        /** Debug: pitch strength of the last frame, 0..1. */
        double voicing;

        private double hpPrev, hpOut, lp;
        private final double[] band = new double[FRAME];
        private final double[] history = new double[300];   // 30 s of levels, for the background estimate
        private int histN, histPos;
        private double floor = 30;
        private int frameNo;
        private final boolean[] cry = new boolean[200];      // last 20 s: frame was loud and voiced
        private int cryPos;
        private boolean crying;

        boolean feed(short[] pcm) {
            // band-pass about 250-3500 Hz: drops rumble, hum and the heartbeat sound's thump
            double sum = 0;
            for (int i = 0; i < FRAME; i++) {
                double x = pcm[i] / 32768.0;
                hpOut = 0.906 * (hpOut + x - hpPrev);   // high-pass ~250 Hz
                hpPrev = x;
                lp += 0.58 * (hpOut - lp);              // low-pass ~3.5 kHz
                band[i] = lp;
                sum += lp * lp;
            }
            double rms = Math.sqrt(sum / FRAME);
            level = rms <= 1e-6 ? 0 : Math.max(0, 20 * Math.log10(rms) + 96);
            if (paused) {
                record(false);
                crying = false;
                return false;
            }
            if (ignoreFrames > 0) {
                ignoreFrames--;
                record(false);
                return crying;
            }
            // background: the 20th percentile of the last 30 s (the quiet moments between bursts)
            history[histPos] = level; histPos = (histPos + 1) % history.length; if (histN < history.length) histN++;
            if (++frameNo % 10 == 0 || histN < 20) {
                double[] s = Arrays.copyOf(history, histN);
                Arrays.sort(s);
                floor = s[(int) (histN * 0.2)];
            }
            int sens = Math.max(1, Math.min(10, sensitivity));
            double above = 22 - 1.6 * sens;                   // dB over the background: 20.4 .. 6
            // loud and clearly pitched; or, over steady noise (fan, white noise), a strong pitch a little above it
            voicing = level > 34 && level > floor + 2 ? pitchStrength() : 0;
            boolean c = (level > floor + above && voicing > 0.5) || (level > floor + Math.max(2, above / 3) && voicing > 0.45);
            record(c);

            int last6 = count(60), runs = runs(60);
            int need = 20 - sens;                             // frames of crying in the last 6 s: 19 .. 10
            if (!crying && last6 >= need && runs >= 2) crying = true;
            else if (crying && count(200) <= 3) crying = false;
            return crying;
        }

        /** Strongest normalised autocorrelation for a pitch of 250-700 Hz, in 32 ms pieces. */
        private double pitchStrength() {
            int win = 512, minLag = RATE / 700, maxLag = RATE / 250;
            double best = 0;
            for (int start = 0; start + win + maxLag <= FRAME; start += 256) {
                double e0 = 0;
                for (int i = start; i < start + win; i++) e0 += band[i] * band[i];
                if (e0 <= 1e-12) continue;
                for (int lag = minLag; lag <= maxLag; lag++) {
                    double c = 0, e1 = 0;
                    for (int i = start; i < start + win; i++) {
                        double y = band[i + lag];
                        c += band[i] * y;
                        e1 += y * y;
                    }
                    if (e1 <= 1e-12) continue;
                    double r = c / Math.sqrt(e0 * e1);
                    if (r > best) best = r;
                }
            }
            return best;
        }

        private void record(boolean c) { cry[cryPos] = c; cryPos = (cryPos + 1) % cry.length; }

        private int count(int frames) {
            int n = 0;
            for (int k = 1; k <= frames; k++) if (cry[(cryPos - k + cry.length) % cry.length]) n++;
            return n;
        }

        /** Separate bursts in the last frames (crying comes in bursts, a slammed door does not). */
        private int runs(int frames) {
            int n = 0; boolean prev = false;
            for (int k = frames; k >= 1; k--) {
                boolean c = cry[(cryPos - k + cry.length) % cry.length];
                if (c && !prev) n++;
                prev = c;
            }
            return n;
        }

        boolean crying() { return crying; }
    }
}
