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
 * about 250-700 Hz, and comes in long bursts (half a second or more each). Steady sounds such as
 * white noise, rain, fans, waves or shushing have no pitch, so they do not count, even when they
 * are loud; talking is pitched but made of short syllables, so it does not count either.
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

    /** How long a muted microphone is given before it is opened anew, in frames (10 s). */
    private static final int RETRY = 100;

    /** The microphone, already recording, or null. */
    private static AudioRecord open() {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min, FRAME * 2 * 4);
        int[] sources = {MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.DEFAULT};
        for (int src : sources) {
            AudioRecord rec = null;
            try {
                rec = new AudioRecord(src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording();
                    return rec;
                }
            } catch (Exception e) {
                Log.w(TAG, "microphone source " + src, e);
            }
            if (rec != null) rec.release();
        }
        return null;
    }

    private static void release(AudioRecord rec) {
        try { rec.stop(); } catch (Exception ignored) {}
        rec.release();
    }

    private void loop() {
        AudioRecord rec = null;
        boolean crying = false, blocked = false;
        int silentFrames = 0, levelFrames = 0;
        double levelSum = 0;
        try {
            rec = open();
            if (rec == null) { blocked = true; postBlocked(true); Log.w(TAG, "no microphone"); }
            else Log.i(TAG, "listening");
            short[] buf = new short[FRAME];
            while (running) {
                // Android keeps a recording silent for good when it began while the app was not on screen (after
                // an update or a restart), or another app had the microphone: open a new one until it hears again
                if (rec == null || (blocked && silentFrames >= RETRY)) {
                    if (rec != null) release(rec);
                    else Thread.sleep(RETRY * 100L);
                    rec = null;
                    silentFrames = 0;
                    rec = open();
                    if (rec == null) continue;
                }
                int got = 0;
                while (got < FRAME && running) {
                    int r = rec.read(buf, got, FRAME - got);
                    if (r < 0) {                             // the microphone broke off
                        release(rec);
                        rec = null;
                        if (!blocked) { blocked = true; postBlocked(true); }
                        break;
                    }
                    if (r == 0) { Thread.sleep(50); break; }
                    got += r;
                }
                if (got < FRAME) continue;
                boolean silent = true;
                for (short s : buf) if (s != 0) { silent = false; break; }
                silentFrames = silent ? silentFrames + 1 : 0;
                // 5 s of exact zeros: the mic is muted for us; after that it stays so until a real sound
                boolean nowBlocked = silent && (blocked || silentFrames > 50);
                if (nowBlocked != blocked) {
                    blocked = nowBlocked;
                    if (!blocked) an.relearn();              // the muted time says nothing about the room
                    postBlocked(blocked);
                }
                boolean c = an.feed(buf);
                if (c != crying) { crying = c; postCrying(c); }
                levelSum += an.level; levelFrames++;
                if (levelFrames >= 50) {                     // the level every 5 s
                    if (!blocked) postLevel((float) (levelSum / levelFrames));
                    levelSum = 0; levelFrames = 0;
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.w(TAG, "cry detector stopped", e);
        } finally {
            if (rec != null) release(rec);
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
        /** The app plays a recording that has pitched parts itself (the waves): a cry must stand clearly above it. */
        volatile boolean strict;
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
        private final int[] lagAt = new int[200];            // and its pitch (autocorrelation lag)
        private int cryPos;
        private boolean crying;

        /** Forget the background and the cries so far, and learn the room again. */
        void relearn() {
            histN = histPos = 0;
            floor = 30;
            Arrays.fill(cry, false);
            Arrays.fill(lagAt, 0);
            pending = -1;
            crying = false;
        }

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
                pending = -1;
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
            boolean c = strict
                    ? level > floor + above + 6 && voicing > 0.6
                    : (level > floor + above && voicing > 0.5) || (level > floor + Math.max(2, above / 3) && voicing > 0.45);
            lastVoiced = c;
            lagAt[cryPos] = c ? lastLag : 0;
            record(c);

            int last6 = count(60);
            int need = 20 - sens;                             // frames of crying in the last 6 s: 19 .. 10
            // the first 5 s only learn the room's background; then three long cries (0.5 s or more, each
            // on one steady pitch) in the last 10 s: talking is short syllables whose pitch jumps,
            // a door or a toy is one short sound
            // ... and it goes on: crying is told only after 10 s more of it (a squeal, a laugh or a call
            // stops within a few seconds; a baby who cries keeps crying)
            if (!crying) {
                if (pending < 0) {
                    if (histN >= WARMUP && last6 >= need && longRuns(100, LONG) >= 3) pending = 0;
                } else if (longRuns(50, LONG) == 0) {
                    pending = -1;                                // 5 s without a cry: it was something else
                } else if (++pending >= CONFIRM && longRuns(100, LONG) >= 3) {
                    crying = true;
                    pending = -1;
                }
            }
            else if (crying && count(200) <= 3) crying = false;
            return crying;
        }

        /**
         * How clearly the whole frame is one baby's voice. The true pitch of five 32 ms pieces is found
         * by normalised autocorrelation over 140-730 Hz (the shortest period that is nearly as strong as
         * the best, so not an octave); a piece counts only if that pitch is 330 Hz or higher: grown-ups
         * speak lower (the band filter removes their fundamental, which would make them look an octave
         * higher if only high pitches were searched). The result is the 4th best piece, and only if the
         * four agree on the pitch; pieces that are mostly a pause do not count.
         */
        private double pitchStrength() {
            int win = 512, minLag = RATE / 730, maxLag = RATE / 140, cryLag = RATE / 330, nw = 0;
            double all = 0;
            for (int i = 0; i < FRAME; i++) all += band[i] * band[i];
            double perSample = all / FRAME;
            double[] rs = new double[8], r = new double[maxLag + 1];
            int[] lags = new int[8];
            for (int start = 0; start + win + maxLag <= FRAME; start += 240) {
                double e0 = 0, best = 0;
                int bestLag = 0;
                for (int i = start; i < start + win; i++) e0 += band[i] * band[i];
                if (e0 > 1e-12 && e0 / win > 0.35 * perSample) {
                    double top = 0;
                    for (int lag = minLag; lag <= maxLag; lag++) {
                        double c = 0, e1 = 0;
                        for (int i = start; i < start + win; i++) {
                            double y = band[i + lag];
                            c += band[i] * y;
                            e1 += y * y;
                        }
                        r[lag] = e1 <= 1e-12 ? 0 : c / Math.sqrt(e0 * e1);
                        if (r[lag] > top) top = r[lag];
                    }
                    // the shortest period nearly as strong as the best one (at a local peak)
                    for (int lag = minLag + 1; lag < maxLag; lag++) {
                        if (r[lag] >= 0.9 * top && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) { best = r[lag]; bestLag = lag; break; }
                    }
                    if (bestLag > cryLag) best = 0;   // lower than 330 Hz: not a baby
                }
                rs[nw] = best; lags[nw] = bestLag; nw++;
            }
            // the four strongest pieces
            Integer[] idx = new Integer[nw];
            for (int i = 0; i < nw; i++) idx[i] = i;
            final double[] fr = rs;
            Arrays.sort(idx, new java.util.Comparator<Integer>() {
                public int compare(Integer a, Integer b) { return Double.compare(fr[b], fr[a]); }
            });
            int use = Math.min(4, nw);
            if (use == 0) return 0;
            int[] l = new int[use];
            for (int i = 0; i < use; i++) l[i] = lags[idx[i]];
            Arrays.sort(l);
            double mid = l[use / 2];
            lastLag = (int) mid;
            for (int v : l) if (v == 0 || Math.abs(v - mid) > 0.15 * mid) return 0;   // the pieces disagree: not one voice
            return rs[idx[use - 1]];
        }

        private void record(boolean c) { cry[cryPos] = c; cryPos = (cryPos + 1) % cry.length; }

        private int count(int frames) {
            int n = 0;
            for (int k = 1; k <= frames; k++) if (cry[(cryPos - k + cry.length) % cry.length]) n++;
            return n;
        }

        static final int WARMUP = 50;   // frames (5 s)
        static final int LONG = 5;      // frames (0.5 s): a cry, not a syllable
        static final int CONFIRM = 100; // frames (10 s) the crying must go on before it is told
        private int pending = -1;       // frames since it first sounded like crying; -1 = not now

        /**
         * Unbroken bursts of at least minLen frames in the last frames, each on one pitch: the pitch
         * may glide (as a cry rises and falls) but not jump by more than a fifth from frame to frame.
         * Syllables of talk are shorter, and talk and music change pitch in jumps.
         */
        private int longRuns(int frames, int minLen) {
            int n = 0, len = 0, prev = 0;
            for (int k = frames; k >= 1; k--) {
                int at = (cryPos - k + cry.length) % cry.length;
                int lag = lagAt[at];
                boolean on = cry[at];
                if (on && len > 0 && Math.abs(lag - prev) > 0.2 * prev) { if (len >= minLen) n++; len = 0; }
                if (on) { len++; prev = lag; }
                else { if (len >= minLen) n++; len = 0; }
            }
            if (len >= minLen) n++;
            return n;
        }

        boolean crying() { return crying; }
        private boolean lastVoiced;
        private int lastLag;
    }
}
