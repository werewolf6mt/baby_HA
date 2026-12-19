package com.babyroom.panel;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;

import java.util.Random;

/**
 * Sleep sounds made by the phone itself, with no files and no network: white and pink
 * noise, a vacuum cleaner, rhythmic shushing, a slow heartbeat and ocean-like waves. They never end and never
 * repeat, so there is no gap when they "loop". Fades in at the start and when the gain changes.
 */
final class SoundGen {
    static final String[] KINDS = {"white", "pink", "vacuum", "shush", "heart", "waves"};

    private static final int RATE = 22050;
    private static final String TAG = "BabyRoomPlayer";

    private final String kind;
    private final AudioTrack track;
    private volatile boolean running = true, paused;
    private volatile float target;       // wanted gain 0..1
    private float gain;                  // current gain, moves smoothly toward target
    private final Thread thread;

    SoundGen(String kind, float gain) {
        this.kind = kind;
        this.target = gain;
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE / 2 * 2), AudioTrack.MODE_STREAM);
        thread = new Thread(new Runnable() { public void run() { loop(); } }, "sound-gen");
        thread.setPriority(Thread.MAX_PRIORITY);
        track.play();
        thread.start();
    }

    static boolean known(String kind) {
        for (String k : KINDS) if (k.equals(kind)) return true;
        return false;
    }

    void setGain(float g) { target = Math.max(0f, Math.min(1f, g)); }

    void pause() { paused = true; try { track.pause(); } catch (Exception ignored) {} }

    void resume() { paused = false; gain = 0f; try { track.play(); } catch (Exception ignored) {} }

    boolean paused() { return paused; }

    void release() {
        running = false;
        thread.interrupt();
        try { thread.join(500); } catch (InterruptedException ignored) {}
        try { track.stop(); } catch (Exception ignored) {}
        track.release();
    }

    // ------------------------------------------------------------------ synthesis
    private void loop() {
        short[] buf = new short[RATE / 10];          // 100 ms per write
        Synth syn = new Synth(kind);
        float step = 1f / (RATE * 2f);              // a full fade takes 2 s
        try {
            while (running) {
                if (paused) { Thread.sleep(50); continue; }
                for (int i = 0; i < buf.length; i++) {
                    if (gain < target) gain = Math.min(target, gain + step);
                    else if (gain > target) gain = Math.max(target, gain - step * 4);
                    double v = syn.next() * gain;
                    if (v > 1) v = 1; else if (v < -1) v = -1;
                    buf[i] = (short) (v * 32000);
                }
                track.write(buf, 0, buf.length);
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.w(TAG, "sound generator stopped", e);
        }
    }

    /** The sound itself, sample by sample (plain Java, so it can be checked off the phone). */
    static final class Synth {
        private final String kind;
        private final Random rnd = new Random();
        private double b0, b1, b2, b3, b4, b5, b6;   // pink filter (Paul Kellet)
        private double brown, hp, prev;
        private long n;
        // The vacuum cleaner, after the measured spectrum of a real one: a motor turning 74.5 times a second, heard
        // at these multiples (about 150, 300, 370, 445, 600 Hz, and its fan's whistle at 2600 and 4300 Hz) ...
        private static final int[] MOTOR = {2, 4, 5, 6, 8, 35, 58};
        private static final double[] MOTOR_AMP = {0.075, 0.095, 0.133, 0.084, 0.028, 0.047, 0.013};
        // ... over rushing air: noise in these bands
        private static final double[] AIR_HZ = {110, 200, 330, 480, 700, 1000, 1500, 2200, 3300, 5000, 8000};
        private static final double[] AIR_AMP = {-0.106, -0.346, 0.117, 0.577, 0.115, -0.027, -0.014, -0.166, 0.125, -0.060, 0.061};
        private final double[] motor = new double[MOTOR.length], wobble = new double[MOTOR.length];
        private final double[] air1 = new double[AIR_HZ.length], air2 = new double[AIR_HZ.length];
        private double speed, w1, w2;

        private double vacuum(double w) {
            double out = 0;
            for (int i = 0; i < AIR_HZ.length; i++) {        // band-pass filters, Q 1.3
                double c = AIR_COS[i], al = AIR_AL[i];
                double y = (al * (w - w2) + 2 * c * air1[i] - (1 - al) * air2[i]) / (1 + al);
                air2[i] = air1[i];
                air1[i] = y;
                out += AIR_AMP[i] * y;
            }
            w2 = w1;
            w1 = w;
            // the load on the motor changes a little all the time: its speed and each tone's strength wander
            speed += 0.0006 * (rnd.nextFloat() * 2 - 1 - speed);
            double turn = 2 * Math.PI * 74.5 * (1 + speed) / RATE;
            for (int i = 0; i < MOTOR.length; i++) {
                wobble[i] += 0.002 * (rnd.nextFloat() * 2 - 1 - wobble[i]);
                motor[i] += turn * MOTOR[i];
                if (motor[i] > 2 * Math.PI) motor[i] -= 2 * Math.PI;
                out += MOTOR_AMP[i] * (1 + 12 * wobble[i]) * Math.sin(motor[i]);
            }
            return Math.tanh(out);
        }

        private static final double[] AIR_COS = new double[AIR_HZ.length], AIR_AL = new double[AIR_HZ.length];
        static {
            for (int i = 0; i < AIR_HZ.length; i++) {
                double w = 2 * Math.PI * AIR_HZ[i] / RATE;
                AIR_COS[i] = Math.cos(w);
                AIR_AL[i] = Math.sin(w) / 2.6;
            }
        }

        Synth(String kind) { this.kind = kind; }

        /**
         * One heart sound. A real heartbeat is mostly below 100 Hz, which a phone's small speaker cannot
         * play (the old version was nearly silent on it). So: a deep thump (220 Hz falling to 80 Hz) with
         * strong overtones and a soft tap at the start; the ear still hears the low beat from the overtones.
         */
        private static double beat(double p, double noise) {
            if (p < 0 || p > 0.22) return 0;
            double phase = 2 * Math.PI * (80 * p + 4.0 * (1 - Math.exp(-35 * p)));
            double env = (1 - Math.exp(-p * 500)) * Math.exp(-p * 20);
            double tone = Math.tanh(5 * Math.sin(phase)) / Math.tanh(5) + 0.45 * Math.sin(2 * phase) + 0.2 * Math.sin(4 * phase);
            return env * (tone * 0.55 + noise * Math.exp(-p * 70) * 0.35);
        }

        double next() {
            double w = rnd.nextFloat() * 2 - 1;
            double t = (double) n++ / RATE;
            switch (kind) {
                case "white":
                    return w * 0.33;
                case "pink": {
                    b0 = 0.99886 * b0 + w * 0.0555179; b1 = 0.99332 * b1 + w * 0.0750759;
                    b2 = 0.96900 * b2 + w * 0.1538520; b3 = 0.86650 * b3 + w * 0.3104856;
                    b4 = 0.55000 * b4 + w * 0.5329522; b5 = -0.7616 * b5 - w * 0.0168980;
                    double v = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362) * 0.11;
                    b6 = w * 0.115926;
                    return v;
                }
                case "vacuum":
                    return vacuum(w);
                case "waves": {
                    brown = (brown + 0.02 * w) / 1.02;
                    double ph = (t % 9.0) / 9.0;             // a wave every ~9 s: swell, crash, wash back
                    double env = 0.25 + 0.75 * Math.pow(Math.sin(Math.PI * ph), 2);
                    hp = 0.97 * (hp + w - prev);              // a little hiss on the crest
                    prev = w;
                    return Math.tanh((brown * 2.6 * env + hp * 0.10 * env * env) * 2.0) * 0.9;
                }
                case "shush": {
                    hp = 0.9 * (hp + w - prev);               // "shhh" about every 1.8 s
                    prev = w;
                    double ph = (t % 1.8) / 1.8;
                    double env = ph < 0.12 ? ph / 0.12 : ph < 0.55 ? 1 : ph < 0.8 ? 1 - (ph - 0.55) / 0.25 : 0;
                    return hp * (0.09 + 0.40 * env);
                }
                case "heart": {
                    double ph = t % 0.9;                      // ~66 beats a minute: "lub", then a softer "dub"
                    return beat(ph, w) + 0.65 * beat(ph - 0.28, w) + w * 0.012;
                }
                default:
                    return 0;
            }
        }
    }
}
