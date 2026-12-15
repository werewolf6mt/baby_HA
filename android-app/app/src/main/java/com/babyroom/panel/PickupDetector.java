package com.babyroom.panel;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;

/**
 * Detects the phone being picked up or moved from where it rests, using only the accelerometer
 * (works on the J7 J700H, which has no "pick-up" or significant-motion sensor).
 *
 * The resting direction of gravity is learnt slowly; a tilt of more than ~18° from it,
 * or a clear jolt, counts as a pick-up.
 */
final class PickupDetector implements SensorEventListener {
    interface Listener { void onPickedUp(); }

    private static final float TILT_COS = (float) Math.cos(Math.toRadians(18));
    private static final float JOLT = 2.2f;           // m/s² away from gravity
    private static final long COOLDOWN_MS = 4000;

    private final SensorManager sm;
    private final Sensor accel;
    private final Listener listener;
    private final float[] rest = new float[3];
    private boolean haveRest;
    private long lastFire, startedAt;

    PickupDetector(Context c, Listener l) {
        sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        accel = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        listener = l;
    }

    boolean available() { return accel != null; }

    void start() {
        if (accel == null) return;
        haveRest = false;
        startedAt = SystemClock.elapsedRealtime();
        sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL);
    }

    void stop() {
        if (sm != null) sm.unregisterListener(this);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float x = e.values[0], y = e.values[1], z = e.values[2];
        float g = (float) Math.sqrt(x * x + y * y + z * z);
        if (g < 1f) return;
        long now = SystemClock.elapsedRealtime();

        if (!haveRest) {
            rest[0] = x / g; rest[1] = y / g; rest[2] = z / g;
            haveRest = true;
            return;
        }
        float cos = (x * rest[0] + y * rest[1] + z * rest[2]) / g;
        boolean tilted = cos < TILT_COS;
        boolean jolt = Math.abs(g - SensorManager.GRAVITY_EARTH) > JOLT;

        if ((tilted || jolt) && now - startedAt > 2000 && now - lastFire > COOLDOWN_MS) {
            lastFire = now;
            listener.onPickedUp();
        }
        // Follow the resting direction slowly, so a phone put back in a new position settles again.
        float a = tilted ? 0.02f : 0.05f;
        float rx = rest[0] + a * (x / g - rest[0]), ry = rest[1] + a * (y / g - rest[1]), rz = rest[2] + a * (z / g - rest[2]);
        float n = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        rest[0] = rx / n; rest[1] = ry / n; rest[2] = rz / n;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
