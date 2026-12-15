package com.babyroom.panel.esphome;

/** ESPHome entity types this app exposes. Pure Java; message/field numbers follow esphome api.proto. */
public final class Entities {
    private Entities() {}

    public static final int CATEGORY_NONE = 0, CATEGORY_CONFIG = 1, CATEGORY_DIAGNOSTIC = 2;

    public abstract static class Entity {
        public final int key;
        public final String objectId, name, icon;
        public int category = CATEGORY_NONE;

        Entity(int key, String objectId, String name, String icon) {
            this.key = key; this.objectId = objectId; this.name = name; this.icon = icon;
        }

        abstract int infoType();
        abstract byte[] info();
        /** -1 when the entity has no state (buttons). */
        abstract int stateType();
        abstract byte[] state();
    }

    // ------------------------------------------------------------------ media player
    public static final int MP_STATE_IDLE = 1, MP_STATE_PLAYING = 2, MP_STATE_PAUSED = 3, MP_STATE_ANNOUNCING = 4;
    public static final int CMD_PLAY = 0, CMD_PAUSE = 1, CMD_STOP = 2, CMD_MUTE = 3, CMD_UNMUTE = 4, CMD_TOGGLE = 5,
            CMD_VOLUME_UP = 6, CMD_VOLUME_DOWN = 7;

    /** Home Assistant MediaPlayerEntityFeature bits. */
    public static final int F_PAUSE = 1, F_VOLUME_SET = 4, F_VOLUME_MUTE = 8, F_PLAY_MEDIA = 512, F_VOLUME_STEP = 1024,
            F_STOP = 4096, F_PLAY = 16384, F_BROWSE_MEDIA = 131072, F_MEDIA_ANNOUNCE = 1048576;

    public static final class MediaPlayer extends Entity {
        public volatile int state = MP_STATE_IDLE;
        public volatile float volume = 0.3f;
        public volatile boolean muted = false;
        public int featureFlags = F_PAUSE | F_VOLUME_SET | F_VOLUME_MUTE | F_PLAY_MEDIA | F_VOLUME_STEP | F_STOP
                | F_PLAY | F_BROWSE_MEDIA | F_MEDIA_ANNOUNCE;

        public MediaPlayer(int key, String objectId, String name, String icon) { super(key, objectId, name, icon); }

        int infoType() { return 63; }

        byte[] info() {
            // No supported_formats on purpose: Home Assistant then sends the media URL directly
            // instead of transcoding it through its ffmpeg proxy (keeps load off the server).
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon)
                    .uint(7, category).bool(8, true).uint(11, featureFlags).toBytes();
        }

        int stateType() { return 64; }

        byte[] state() {
            return new Proto.Writer().fixed32(1, key).uint(2, state).flt(3, volume).bool(4, muted).toBytes();
        }
    }

    // ------------------------------------------------------------------ number
    public static final class Number extends Entity {
        public final float min, max, step;
        public final String unit;
        public volatile float value;

        public Number(int key, String objectId, String name, String icon, float min, float max, float step, String unit) {
            super(key, objectId, name, icon);
            this.min = min; this.max = max; this.step = step; this.unit = unit;
        }

        int infoType() { return 49; }

        byte[] info() {
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon)
                    .flt(6, min).flt(7, max).flt(8, step).uint(10, category).str(11, unit)
                    .uint(12, 2 /* slider */).toBytes();
        }

        int stateType() { return 50; }

        byte[] state() { return new Proto.Writer().fixed32(1, key).flt(2, value).toBytes(); }
    }

    // ------------------------------------------------------------------ switch
    public static final class Switch extends Entity {
        public volatile boolean on;

        public Switch(int key, String objectId, String name, String icon) { super(key, objectId, name, icon); }

        int infoType() { return 17; }

        byte[] info() {
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon)
                    .uint(8, category).toBytes();
        }

        int stateType() { return 26; }

        byte[] state() { return new Proto.Writer().fixed32(1, key).bool(2, on).toBytes(); }
    }

    // ------------------------------------------------------------------ button
    public static final class Button extends Entity {
        public Button(int key, String objectId, String name, String icon) { super(key, objectId, name, icon); }

        int infoType() { return 61; }

        byte[] info() {
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon)
                    .uint(7, category).toBytes();
        }

        int stateType() { return -1; }

        byte[] state() { return null; }
    }

    // ------------------------------------------------------------------ select
    public static final class Select extends Entity {
        /** Can be replaced (e.g. the sound list); call EspApiServer.reconnectAll() so clients list it again. */
        public volatile String[] options;
        public volatile String state;

        public Select(int key, String objectId, String name, String icon, String[] options) {
            super(key, objectId, name, icon);
            this.options = options;
            this.state = options.length > 0 ? options[0] : "";
        }

        public boolean has(String option) {
            for (String o : options) if (o.equals(option)) return true;
            return false;
        }

        int infoType() { return 52; }

        byte[] info() {
            Proto.Writer w = new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon);
            for (String o : options) w.str(6, o);
            return w.uint(8, category).toBytes();
        }

        int stateType() { return 53; }

        byte[] state() { return new Proto.Writer().fixed32(1, key).str(2, state).toBytes(); }
    }

    // ------------------------------------------------------------------ binary sensor
    public static final class BinarySensor extends Entity {
        public final String deviceClass;
        public volatile boolean on;

        public BinarySensor(int key, String objectId, String name, String icon, String deviceClass) {
            super(key, objectId, name, icon);
            this.deviceClass = deviceClass;
        }

        int infoType() { return 12; }

        byte[] info() {
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, deviceClass)
                    .str(8, icon).uint(9, category).toBytes();
        }

        int stateType() { return 21; }

        byte[] state() { return new Proto.Writer().fixed32(1, key).bool(2, on).toBytes(); }
    }

    // ------------------------------------------------------------------ sensor
    public static final int STATE_CLASS_MEASUREMENT = 1;

    public static final class Sensor extends Entity {
        public final String unit, deviceClass;
        public final int decimals;
        public volatile float value;
        public volatile boolean missing = true;

        public Sensor(int key, String objectId, String name, String icon, String unit, int decimals, String deviceClass) {
            super(key, objectId, name, icon);
            this.unit = unit; this.decimals = decimals; this.deviceClass = deviceClass;
        }

        int infoType() { return 16; }

        byte[] info() {
            return new Proto.Writer().str(1, objectId).fixed32(2, key).str(3, name).str(5, icon)
                    .str(6, unit).int32(7, decimals).str(9, deviceClass).uint(10, STATE_CLASS_MEASUREMENT)
                    .uint(13, category).toBytes();
        }

        int stateType() { return 25; }

        byte[] state() { return new Proto.Writer().fixed32(1, key).flt(2, value).bool(3, missing).toBytes(); }
    }
}
