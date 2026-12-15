package com.babyroom.panel.esphome;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/** Minimal protobuf (proto3) encoder/decoder for the ESPHome native API. Pure Java. */
public final class Proto {
    public static final Charset UTF8 = Charset.forName("UTF-8");

    private Proto() {}

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void varint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        private void tag(int field, int wireType) { varint(((long) field << 3) | wireType); }

        private void le32(int v) {
            out.write(v & 0xFF);
            out.write((v >>> 8) & 0xFF);
            out.write((v >>> 16) & 0xFF);
            out.write((v >>> 24) & 0xFF);
        }

        /** uint32 / enum. Zero is omitted (proto3 default). */
        public Writer uint(int field, long v) {
            if (v != 0) { tag(field, 0); varint(v); }
            return this;
        }

        /** int32 (negative values use 10-byte sign-extended varint, as protobuf does). */
        public Writer int32(int field, int v) {
            if (v != 0) { tag(field, 0); varint((long) v); }
            return this;
        }

        public Writer bool(int field, boolean v) {
            if (v) { tag(field, 0); varint(1); }
            return this;
        }

        public Writer str(int field, String s) {
            if (s != null && s.length() > 0) bytes(field, s.getBytes(UTF8));
            return this;
        }

        public Writer bytes(int field, byte[] b) {
            tag(field, 2);
            varint(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        /** fixed32, always written (ESPHome marks entity keys as "force"). */
        public Writer fixed32(int field, int v) {
            tag(field, 5);
            le32(v);
            return this;
        }

        public Writer flt(int field, float v) {
            if (v != 0f || (1f / v) < 0) { tag(field, 5); le32(Float.floatToIntBits(v)); }
            return this;
        }

        public byte[] toBytes() { return out.toByteArray(); }
    }

    /** A decoded message: field number -> last value (Long for varint, Integer for fixed32, byte[] for length-delimited). */
    public static final class Msg {
        private final Map<Integer, Object> f = new HashMap<Integer, Object>();

        public boolean has(int field) { return f.containsKey(field); }

        public long getLong(int field, long def) {
            Object o = f.get(field);
            return o instanceof Long ? (Long) o : def;
        }

        public boolean getBool(int field) { return getLong(field, 0) != 0; }

        public int getFixed32(int field) {
            Object o = f.get(field);
            return o instanceof Integer ? (Integer) o : 0;
        }

        public float getFloat(int field) { return Float.intBitsToFloat(getFixed32(field)); }

        public byte[] getBytes(int field) {
            Object o = f.get(field);
            return o instanceof byte[] ? (byte[]) o : new byte[0];
        }

        public String getString(int field) {
            Object o = f.get(field);
            return o instanceof byte[] ? new String((byte[]) o, UTF8) : "";
        }
    }

    public static Msg parse(byte[] b) throws IOException {
        Msg m = new Msg();
        int[] pos = {0};
        while (pos[0] < b.length) {
            long key = readVarint(b, pos);
            int field = (int) (key >>> 3);
            int wt = (int) (key & 7);
            switch (wt) {
                case 0: m.f.put(field, readVarint(b, pos)); break;
                case 1: pos[0] += 8; break;
                case 2: {
                    int len = (int) readVarint(b, pos);
                    if (len < 0 || pos[0] + len > b.length) throw new IOException("bad length");
                    byte[] v = new byte[len];
                    System.arraycopy(b, pos[0], v, 0, len);
                    pos[0] += len;
                    m.f.put(field, v);
                    break;
                }
                case 5: {
                    if (pos[0] + 4 > b.length) throw new IOException("truncated fixed32");
                    int v = (b[pos[0]] & 0xFF) | ((b[pos[0] + 1] & 0xFF) << 8)
                            | ((b[pos[0] + 2] & 0xFF) << 16) | ((b[pos[0] + 3] & 0xFF) << 24);
                    pos[0] += 4;
                    m.f.put(field, v);
                    break;
                }
                default: throw new IOException("unsupported wire type " + wt);
            }
        }
        return m;
    }

    private static long readVarint(byte[] b, int[] pos) throws IOException {
        long result = 0;
        int shift = 0;
        while (true) {
            if (pos[0] >= b.length) throw new IOException("truncated varint");
            int c = b[pos[0]++] & 0xFF;
            result |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) return result;
            shift += 7;
            if (shift > 63) throw new IOException("varint too long");
        }
    }

    public static long readVarint(InputStream in) throws IOException {
        long result = 0;
        int shift = 0;
        while (true) {
            int c = in.read();
            if (c < 0) throw new EOFException();
            result |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) return result;
            shift += 7;
            if (shift > 63) throw new IOException("varint too long");
        }
    }

    /** Plaintext ESPHome frame: 0x00, varint(size), varint(type), payload. */
    public static byte[] frame(int type, byte[] payload) {
        Writer h = new Writer();
        h.out.write(0);
        h.varint(payload.length);
        h.varint(type);
        h.out.write(payload, 0, payload.length);
        return h.toBytes();
    }
}
