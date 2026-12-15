package com.babyroom.panel.esphome;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ESPHome API encryption: Noise_NNpsk0_25519_ChaChaPoly_SHA256, responder (device) side.
 * Pure Java (X25519 and ChaCha20-Poly1305 are not in Android 6's crypto provider).
 *
 * Handshake: client -> psk, e ; device -> e, ee. Prologue "NoiseAPIInit\0\0".
 */
public final class Noise {
    private Noise() {}

    static final byte[] PROTOCOL = ascii("Noise_NNpsk0_25519_ChaChaPoly_SHA256");
    static final byte[] PROLOGUE = {'N', 'o', 'i', 's', 'e', 'A', 'P', 'I', 'I', 'n', 'i', 't', 0, 0};
    private static final SecureRandom RNG = new SecureRandom();

    /** A new random 32-byte key, base64 (the form Home Assistant asks for). */
    public static String newKeyBase64() {
        byte[] k = new byte[32];
        RNG.nextBytes(k);
        return Base64.encode(k);
    }

    /** null when the text is not a base64 32-byte key. */
    public static byte[] decodeKey(String b64) {
        if (b64 == null) return null;
        byte[] k = Base64.decode(b64.trim());
        return k != null && k.length == 32 ? k : null;
    }

    // ====================================================================== handshake
    /** Result of a finished handshake: one cipher to read, one to write. */
    public static final class Session {
        public final CipherState rx, tx;
        Session(CipherState rx, CipherState tx) { this.rx = rx; this.tx = tx; }
    }

    /** Responder handshake state for one connection. */
    public static final class Responder {
        private byte[] ck, h;
        private final CipherState c = new CipherState();
        private final byte[] psk;
        private byte[] re;

        public Responder(byte[] psk) {
            this.psk = psk;
            h = PROTOCOL.length <= 32 ? Arrays.copyOf(PROTOCOL, 32) : sha256(PROTOCOL);
            ck = h.clone();
            mixHash(PROLOGUE);
        }

        /** Reads the client's first message (psk, e). Throws on a wrong key. */
        public void readMessage1(byte[] msg) throws Exception {
            if (msg.length < 32) throw new IllegalArgumentException("handshake too short");
            mixKeyAndHash(psk);                            // psk
            re = Arrays.copyOfRange(msg, 0, 32);           // e
            mixHash(re);
            mixKey(re);
            decryptAndHash(Arrays.copyOfRange(msg, 32, msg.length));   // payload (empty, authenticated)
        }

        /** Builds the reply (e, ee) and returns it with the transport ciphers. */
        public byte[] writeMessage2(Session[] out) throws Exception {
            byte[] ePriv = new byte[32];
            RNG.nextBytes(ePriv);
            byte[] ePub = X25519.publicKey(ePriv);
            mixHash(ePub);                                  // e
            mixKey(ePub);
            mixKey(X25519.shared(ePriv, re));               // ee
            byte[] payload = encryptAndHash(new byte[0]);
            byte[][] k = hkdf(ck, new byte[0], 2);
            CipherState c1 = new CipherState(), c2 = new CipherState();
            c1.key = Arrays.copyOf(k[0], 32);
            c2.key = Arrays.copyOf(k[1], 32);
            out[0] = new Session(c1, c2);                   // initiator sends with c1, so we read with it
            byte[] m = new byte[32 + payload.length];
            System.arraycopy(ePub, 0, m, 0, 32);
            System.arraycopy(payload, 0, m, 32, payload.length);
            return m;
        }

        private void mixHash(byte[] data) { h = sha256(h, data); }

        private void mixKey(byte[] ikm) {
            byte[][] o = hkdf(ck, ikm, 2);
            ck = o[0];
            c.key = Arrays.copyOf(o[1], 32);
            c.n = 0;
        }

        private void mixKeyAndHash(byte[] ikm) {
            byte[][] o = hkdf(ck, ikm, 3);
            ck = o[0];
            mixHash(o[1]);
            c.key = Arrays.copyOf(o[2], 32);
            c.n = 0;
        }

        private byte[] encryptAndHash(byte[] p) {
            byte[] ct = c.encrypt(h, p);
            mixHash(ct);
            return ct;
        }

        private void decryptAndHash(byte[] ct) throws Exception {
            byte[] p = c.decrypt(h, ct);
            mixHash(ct);
            if (p == null) throw new SecurityException("Handshake MAC failure");
        }
    }

    // ====================================================================== cipher state
    public static final class CipherState {
        byte[] key;
        long n;

        public byte[] encrypt(byte[] ad, byte[] plain) {
            if (key == null) return plain;
            return ChaChaPoly.seal(key, nonce(n++), ad, plain);
        }

        /** null when the tag does not match. */
        public byte[] decrypt(byte[] ad, byte[] ct) {
            if (key == null) return ct;
            return ChaChaPoly.open(key, nonce(n++), ad, ct);
        }

        private static byte[] nonce(long n) {
            byte[] r = new byte[12];
            for (int i = 0; i < 8; i++) r[4 + i] = (byte) (n >>> (8 * i));
            return r;
        }
    }

    // ====================================================================== hashing
    static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) md.update(p);
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(byte[] key, byte[]... parts) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] p : parts) m.update(p);
            return m.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[][] hkdf(byte[] ck, byte[] ikm, int n) {
        byte[] tk = hmac(ck, ikm);
        byte[][] out = new byte[n][];
        byte[] prev = new byte[0];
        for (int i = 0; i < n; i++) {
            prev = hmac(tk, prev, new byte[]{(byte) (i + 1)});
            out[i] = prev;
        }
        return out;
    }

    static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }

    // ====================================================================== X25519 (RFC 7748)
    static final class X25519 {
        private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
        private static final BigInteger A24 = BigInteger.valueOf(121665);
        private static final byte[] BASE = new byte[32];
        static { BASE[0] = 9; }

        static byte[] publicKey(byte[] priv) { return shared(priv, BASE); }

        static byte[] shared(byte[] priv, byte[] pub) {
            byte[] k = priv.clone();
            k[0] &= (byte) 248;
            k[31] &= 127;
            k[31] |= 64;
            byte[] u = pub.clone();
            u[31] &= 127;
            BigInteger x1 = le(u), x2 = BigInteger.ONE, z2 = BigInteger.ZERO, x3 = x1, z3 = BigInteger.ONE;
            int swap = 0;
            for (int t = 254; t >= 0; t--) {
                int kt = (k[t >>> 3] >>> (t & 7)) & 1;
                swap ^= kt;
                if (swap == 1) { BigInteger a = x2; x2 = x3; x3 = a; a = z2; z2 = z3; z3 = a; }
                swap = kt;
                BigInteger A = x2.add(z2).mod(P), AA = A.multiply(A).mod(P);
                BigInteger B = x2.subtract(z2).mod(P), BB = B.multiply(B).mod(P);
                BigInteger E = AA.subtract(BB).mod(P);
                BigInteger C = x3.add(z3).mod(P), D = x3.subtract(z3).mod(P);
                BigInteger DA = D.multiply(A).mod(P), CB = C.multiply(B).mod(P);
                BigInteger s1 = DA.add(CB).mod(P), s2 = DA.subtract(CB).mod(P);
                x3 = s1.multiply(s1).mod(P);
                z3 = x1.multiply(s2.multiply(s2)).mod(P);
                x2 = AA.multiply(BB).mod(P);
                z2 = E.multiply(AA.add(A24.multiply(E))).mod(P);
            }
            if (swap == 1) { x2 = x3; z2 = z3; }
            return toLe(x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P));
        }

        private static BigInteger le(byte[] b) {
            byte[] be = new byte[b.length + 1];
            for (int i = 0; i < b.length; i++) be[b.length - i] = b[i];
            return new BigInteger(be);
        }

        private static byte[] toLe(BigInteger v) {
            byte[] be = v.toByteArray(), r = new byte[32];
            for (int i = 0; i < 32 && i < be.length; i++) r[i] = be[be.length - 1 - i];
            return r;
        }
    }

    // ====================================================================== ChaCha20-Poly1305 (RFC 8439)
    static final class ChaChaPoly {
        static byte[] seal(byte[] key, byte[] nonce, byte[] ad, byte[] plain) {
            byte[] ct = chacha(key, nonce, 1, plain);
            byte[] tag = tag(key, nonce, ad, ct);
            byte[] r = Arrays.copyOf(ct, ct.length + 16);
            System.arraycopy(tag, 0, r, ct.length, 16);
            return r;
        }

        static byte[] open(byte[] key, byte[] nonce, byte[] ad, byte[] box) {
            if (box.length < 16) return null;
            byte[] ct = Arrays.copyOf(box, box.length - 16);
            byte[] want = tag(key, nonce, ad, ct);
            if (!MessageDigest.isEqual(want, Arrays.copyOfRange(box, box.length - 16, box.length))) return null;
            return chacha(key, nonce, 1, ct);
        }

        private static byte[] tag(byte[] key, byte[] nonce, byte[] ad, byte[] ct) {
            byte[] otk = Arrays.copyOf(block(key, nonce, 0), 32);
            int padAd = (16 - ad.length % 16) % 16, padCt = (16 - ct.length % 16) % 16;
            byte[] m = new byte[ad.length + padAd + ct.length + padCt + 16];
            System.arraycopy(ad, 0, m, 0, ad.length);
            System.arraycopy(ct, 0, m, ad.length + padAd, ct.length);
            int o = ad.length + padAd + ct.length + padCt;
            putLe64(m, o, ad.length);
            putLe64(m, o + 8, ct.length);
            return poly1305(otk, m);
        }

        private static void putLe64(byte[] b, int o, long v) {
            for (int i = 0; i < 8; i++) b[o + i] = (byte) (v >>> (8 * i));
        }

        private static final BigInteger P1305 = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5));

        static byte[] poly1305(byte[] key, byte[] msg) {
            byte[] rb = Arrays.copyOf(key, 16);
            rb[3] &= 15; rb[7] &= 15; rb[11] &= 15; rb[15] &= 15;
            rb[4] &= (byte) 252; rb[8] &= (byte) 252; rb[12] &= (byte) 252;
            BigInteger r = le(rb, 0, 16), s = le(key, 16, 16), acc = BigInteger.ZERO;
            for (int i = 0; i < msg.length; i += 16) {
                int n = Math.min(16, msg.length - i);
                byte[] blk = new byte[n + 1];
                System.arraycopy(msg, i, blk, 0, n);
                blk[n] = 1;
                acc = acc.add(le(blk, 0, n + 1)).multiply(r).mod(P1305);
            }
            acc = acc.add(s);
            byte[] be = acc.toByteArray(), out = new byte[16];
            for (int i = 0; i < 16 && i < be.length; i++) out[i] = be[be.length - 1 - i];
            return out;
        }

        private static BigInteger le(byte[] b, int off, int len) {
            byte[] be = new byte[len + 1];
            for (int i = 0; i < len; i++) be[len - i] = b[off + i];
            return new BigInteger(be);
        }

        static byte[] chacha(byte[] key, byte[] nonce, int counter, byte[] in) {
            byte[] out = new byte[in.length];
            for (int i = 0; i < in.length; i += 64) {
                byte[] ks = block(key, nonce, counter++);
                for (int j = 0; j < 64 && i + j < in.length; j++) out[i + j] = (byte) (in[i + j] ^ ks[j]);
            }
            return out;
        }

        static byte[] block(byte[] key, byte[] nonce, int counter) {
            int[] s = new int[16];
            s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574;
            for (int i = 0; i < 8; i++) s[4 + i] = le32(key, 4 * i);
            s[12] = counter;
            for (int i = 0; i < 3; i++) s[13 + i] = le32(nonce, 4 * i);
            int[] x = s.clone();
            for (int i = 0; i < 10; i++) {
                qr(x, 0, 4, 8, 12); qr(x, 1, 5, 9, 13); qr(x, 2, 6, 10, 14); qr(x, 3, 7, 11, 15);
                qr(x, 0, 5, 10, 15); qr(x, 1, 6, 11, 12); qr(x, 2, 7, 8, 13); qr(x, 3, 4, 9, 14);
            }
            byte[] out = new byte[64];
            for (int i = 0; i < 16; i++) {
                int v = x[i] + s[i];
                out[4 * i] = (byte) v; out[4 * i + 1] = (byte) (v >>> 8);
                out[4 * i + 2] = (byte) (v >>> 16); out[4 * i + 3] = (byte) (v >>> 24);
            }
            return out;
        }

        private static void qr(int[] x, int a, int b, int c, int d) {
            x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
            x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
            x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
            x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
        }

        private static int le32(byte[] b, int o) {
            return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24;
        }
    }

    // ====================================================================== base64 (android.util.Base64 is not on a PC)
    public static final class Base64 {
        private static final String A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

        public static String encode(byte[] b) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < b.length; i += 3) {
                int n = (b[i] & 0xff) << 16 | (i + 1 < b.length ? (b[i + 1] & 0xff) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 0xff : 0);
                sb.append(A.charAt(n >>> 18 & 63)).append(A.charAt(n >>> 12 & 63))
                  .append(i + 1 < b.length ? A.charAt(n >>> 6 & 63) : '=').append(i + 2 < b.length ? A.charAt(n & 63) : '=');
            }
            return sb.toString();
        }

        /** Lenient like Home Assistant: characters outside the alphabet are skipped. null on bad length. */
        static byte[] decode(String s) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            int buf = 0, bits = 0;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch == '=') break;
                int v = A.indexOf(ch);
                if (v < 0) continue;
                buf = buf << 6 | v;
                bits += 6;
                if (bits >= 8) { bits -= 8; o.write(buf >>> bits & 0xff); }
            }
            return o.toByteArray();
        }
    }
}
