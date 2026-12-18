package com.babyroom.panel.esphome;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * ESPHome native API server — encrypted (Noise, like ESPHome's "api: encryption: key:") when a key is set,
 * plaintext otherwise — enough for Home Assistant's ESPHome
 * integration to add this device and use its media player, number, switch, button and sensor entities.
 * Pure Java so it can be tested on a PC.
 */
public final class EspApiServer {

    public interface Handler {
        /** Any argument may be null when Home Assistant did not send it. */
        void onMediaPlayerCommand(Entities.MediaPlayer e, Integer command, Float volume, String url, Boolean announce);
        void onNumberCommand(Entities.Number e, float value);
        void onSwitchCommand(Entities.Switch e, boolean on);
        void onButtonPress(Entities.Button e);
        void onSelectCommand(Entities.Select e, String option);
        /** Home Assistant sent a new encryption key (32 bytes). Store it; it is used from the next connection. */
        boolean onEncryptionKey(byte[] key);
        void log(String msg);
    }

    public static final class DeviceInfo {
        public String name = "baby-room";          // hostname-like, must stay stable
        public String friendlyName = "Baby Room";
        public String macAddress = "02:00:00:00:00:01";
        public String model = "Android";
        public String manufacturer = "Android";
        public String esphomeVersion = "2026.12.0";
        public String compilationTime = "";
        public String suggestedArea = "";
    }

    static final int API_MAJOR = 1, API_MINOR = 12;
    static final String SERVER_INFO = "BabyRoomPanel 1.0";

    private final DeviceInfo info;
    private final Handler handler;
    private final List<Entities.Entity> entities = new ArrayList<Entities.Entity>();
    private final List<Conn> conns = new CopyOnWriteArrayList<Conn>();
    private volatile ServerSocket server;
    private volatile boolean running;
    /** Noise pre-shared key, or null for plaintext. */
    private volatile byte[] psk;
    /** State updates are written to the sockets here, never on the caller's thread: publish() is called from
     *  the app's main thread, and Android closes an app that uses the network there. One thread keeps the order. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "esphome-send");
            t.setDaemon(true);
            return t;
        }
    });

    public EspApiServer(DeviceInfo info, Handler handler) {
        this.info = info;
        this.handler = handler;
    }

    public synchronized void add(Entities.Entity e) { entities.add(e); }

    /** Sets (or clears, with null) the encryption key. Open connections are closed so clients reconnect with it. */
    public void setKey(byte[] key) {
        psk = key == null ? null : key.clone();
        for (Conn c : conns) c.close();
    }

    public boolean encrypted() { return psk != null; }

    /** Drops every client; Home Assistant reconnects at once and reads the entity list again. */
    public void reconnectAll() { for (Conn c : conns) c.close(); }

    private synchronized List<Entities.Entity> snapshot() { return new ArrayList<Entities.Entity>(entities); }

    private Entities.Entity find(int key) {
        for (Entities.Entity e : snapshot()) if (e.key == key) return e;
        return null;
    }

    public int clientCount() { return conns.size(); }

    public void start(final int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(port));
        } catch (IOException e) {
            try { ss.close(); } catch (IOException ignored) {}
            throw e;
        }
        server = ss;
        running = true;
        Thread t = new Thread(new Runnable() {
            public void run() { acceptLoop(); }
        }, "esphome-accept");
        t.setDaemon(true);
        t.start();
        handler.log("ESPHome API listening on port " + port);
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        for (Conn c : conns) c.close();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                final Conn c = new Conn(s);
                conns.add(c);
                Thread t = new Thread(new Runnable() {
                    public void run() { c.run(); }
                }, "esphome-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) handler.log("accept failed: " + e);
            }
        }
    }

    /** Push the current state of an entity to every client that subscribed to states. */
    public void publish(Entities.Entity e) {
        final int type = e.stateType();
        if (type < 0 || conns.isEmpty()) return;
        final byte[] payload = e.state();   // the state as it is now, read on the caller's thread
        sender.execute(new Runnable() {
            public void run() { for (Conn c : conns) if (c.subscribed) c.send(type, payload); }
        });
    }

    // =========================================================================================
    private final class Conn {
        private final Socket sock;
        private OutputStream out;
        volatile boolean subscribed;
        /** Set after a Noise handshake; null on a plaintext connection. */
        private Noise.Session session;
        private final String peer;

        Conn(Socket s) {
            sock = s;
            peer = String.valueOf(s.getRemoteSocketAddress());
        }

        void run() {
            try {
                sock.setTcpNoDelay(true);
                sock.setKeepAlive(true);
                sock.setSoTimeout(180000);  // HA pings every ~20-60 s
                InputStream in = new BufferedInputStream(sock.getInputStream());
                out = sock.getOutputStream();
                handler.log("client connected " + peer);
                int first = in.read();
                if (first < 0) return;
                byte[] key = psk;
                if (first == 1) {
                    if (key == null) {
                        handler.log("client " + peer + " uses an encryption key, but encryption is off on this device");
                        rawWrite(new byte[]{0});   // plaintext reply: the client reports the device does not use encryption
                        return;
                    }
                    if (handshake(in, key)) noiseLoop(in);
                    return;
                }
                if (key != null) {
                    handler.log("client " + peer + " connected without the encryption key");
                    rawWrite(new byte[]{1, 0, 0});  // a Noise frame: the client reports that a key is required
                    return;
                }
                boolean firstFrame = true;
                while (true) {
                    int preamble = firstFrame ? first : in.read();
                    firstFrame = false;
                    if (preamble < 0) break;
                    if (preamble != 0) break;
                    int len = (int) Proto.readVarint(in);
                    int type = (int) Proto.readVarint(in);
                    if (len < 0 || len > 1 << 20) throw new IOException("frame too large: " + len);
                    byte[] payload = new byte[len];
                    int off = 0;
                    while (off < len) {
                        int r = in.read(payload, off, len - off);
                        if (r < 0) throw new EOFException();
                        off += r;
                    }
                    if (!handle(type, payload)) break;
                }
            } catch (EOFException | SocketException ignored) {
                // normal disconnect
            } catch (IOException e) {
                handler.log("client " + peer + " error: " + e);
            } finally {
                close();
                handler.log("client disconnected " + peer);
            }
        }

        // ------------------------------------------------------------------ Noise
        /** Frame: 0x01, length (2 bytes, big-endian), data. */
        private byte[] readNoiseFrame(InputStream in, boolean headerRead) throws IOException {
            if (!headerRead) {
                int p = in.read();
                if (p < 0) throw new EOFException();
                if (p != 1) throw new IOException("bad noise preamble " + p);
            }
            int hi = in.read(), lo = in.read();
            if (hi < 0 || lo < 0) throw new EOFException();
            int len = hi << 8 | lo;
            byte[] b = new byte[len];
            int off = 0;
            while (off < len) {
                int r = in.read(b, off, len - off);
                if (r < 0) throw new EOFException();
                off += r;
            }
            return b;
        }

        private void writeNoiseFrame(byte[] data) throws IOException {
            byte[] f = new byte[data.length + 3];
            f[0] = 1;
            f[1] = (byte) (data.length >>> 8);
            f[2] = (byte) data.length;
            System.arraycopy(data, 0, f, 3, data.length);
            out.write(f);
            out.flush();
        }

        private boolean handshake(InputStream in, byte[] key) throws IOException {
            readNoiseFrame(in, true);                       // client hello (empty)
            byte[] hs = readNoiseFrame(in, false);          // 0x00 + handshake message
            byte[] name = info.name.getBytes(Proto.UTF8), mac = info.macAddress.getBytes(Proto.UTF8);
            byte[] hello = new byte[1 + name.length + 1 + mac.length + 1];
            hello[0] = 1;                                   // Noise_NNpsk0_25519_ChaChaPoly_SHA256
            System.arraycopy(name, 0, hello, 1, name.length);
            System.arraycopy(mac, 0, hello, 2 + name.length, mac.length);
            synchronized (this) { writeNoiseFrame(hello); }
            Noise.Session[] s = new Noise.Session[1];
            byte[] reply;
            try {
                if (hs.length < 1 || hs[0] != 0) throw new IOException("bad handshake");
                Noise.Responder r = new Noise.Responder(key);
                r.readMessage1(java.util.Arrays.copyOfRange(hs, 1, hs.length));
                reply = r.writeMessage2(s);
            } catch (Exception e) {
                handler.log("client " + peer + ": wrong encryption key (" + e.getMessage() + ")");
                byte[] err = ("\u0001Handshake MAC failure").getBytes(Proto.UTF8);
                synchronized (this) { writeNoiseFrame(err); }
                return false;
            }
            byte[] m = new byte[reply.length + 1];
            System.arraycopy(reply, 0, m, 1, reply.length);
            synchronized (this) {
                writeNoiseFrame(m);
                session = s[0];
            }
            handler.log("client " + peer + " encrypted ✓");
            return true;
        }

        private void noiseLoop(InputStream in) throws IOException {
            while (true) {
                byte[] f = readNoiseFrame(in, false);
                byte[] msg = session.rx.decrypt(new byte[0], f);
                if (msg == null || msg.length < 4) throw new IOException("decryption failed");
                int type = (msg[0] & 0xff) << 8 | (msg[1] & 0xff);
                int len = (msg[2] & 0xff) << 8 | (msg[3] & 0xff);
                if (len > msg.length - 4) throw new IOException("bad length");
                if (!handle(type, java.util.Arrays.copyOfRange(msg, 4, 4 + len))) break;
            }
        }

        private synchronized void rawWrite(byte[] b) throws IOException {
            out.write(b);
            out.flush();
        }

        synchronized void send(byte[] frame) {
            if (out == null) return;
            try {
                out.write(frame);
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        synchronized void send(int type, byte[] payload) {
            if (session == null) { send(Proto.frame(type, payload)); return; }
            if (out == null) return;
            byte[] p = new byte[payload.length + 4];
            p[0] = (byte) (type >>> 8); p[1] = (byte) type;
            p[2] = (byte) (payload.length >>> 8); p[3] = (byte) payload.length;
            System.arraycopy(payload, 0, p, 4, payload.length);
            try {
                writeNoiseFrame(session.tx.encrypt(new byte[0], p));
            } catch (IOException e) {
                close();
            }
        }

        void close() {
            conns.remove(this);
            try { sock.close(); } catch (IOException ignored) {}
        }

        /** @return false to close the connection. */
        boolean handle(int type, byte[] payload) throws IOException {
            Proto.Msg m = Proto.parse(payload);
            switch (type) {
                case 1: // HelloRequest
                    handler.log("hello from " + m.getString(1) + " (API " + m.getLong(2, 0) + "." + m.getLong(3, 0) + ")");
                    send(2, new Proto.Writer().uint(1, API_MAJOR).uint(2, API_MINOR)
                            .str(3, SERVER_INFO).str(4, info.name).toBytes());
                    return true;
                case 3: // AuthenticationRequest (deprecated password auth): always accept
                    send(4, new byte[0]);
                    return true;
                case 5: // DisconnectRequest
                    send(6, new byte[0]);
                    return false;
                case 6: // DisconnectResponse
                    return false;
                case 7: // PingRequest
                    send(8, new byte[0]);
                    return true;
                case 8: // PingResponse
                    return true;
                case 9: // DeviceInfoRequest
                    send(10, new Proto.Writer()
                            .str(2, info.name).str(3, info.macAddress).str(4, info.esphomeVersion)
                            .str(5, info.compilationTime).str(6, info.model).str(12, info.manufacturer)
                            .str(13, info.friendlyName).str(16, info.suggestedArea)
                            .bool(19, true).toBytes());   // api_encryption_supported
                    return true;
                case 124: { // NoiseEncryptionSetKeyRequest: Home Assistant gives the device a key
                    byte[] k = m.getBytes(1);
                    boolean ok = k.length == 32 && handler.onEncryptionKey(k);
                    send(125, new Proto.Writer().bool(1, ok).toBytes());
                    if (ok) psk = k.clone();   // next connections must use it
                    return true;
                }
                case 11: // ListEntitiesRequest
                    for (Entities.Entity e : snapshot()) send(e.infoType(), e.info());
                    send(19, new byte[0]);
                    return true;
                case 20: // SubscribeStatesRequest
                    subscribed = true;
                    for (Entities.Entity e : snapshot()) if (e.stateType() >= 0) send(e.stateType(), e.state());
                    return true;
                case 65: { // MediaPlayerCommandRequest
                    Entities.Entity e = find(m.getFixed32(1));
                    if (e instanceof Entities.MediaPlayer) {
                        handler.onMediaPlayerCommand((Entities.MediaPlayer) e,
                                m.getBool(2) ? Integer.valueOf((int) m.getLong(3, 0)) : null,
                                m.getBool(4) ? Float.valueOf(m.getFloat(5)) : null,
                                m.getBool(6) ? m.getString(7) : null,
                                m.getBool(8) ? Boolean.valueOf(m.getBool(9)) : null);
                    }
                    return true;
                }
                case 51: { // NumberCommandRequest
                    Entities.Entity e = find(m.getFixed32(1));
                    if (e instanceof Entities.Number) handler.onNumberCommand((Entities.Number) e, m.getFloat(2));
                    return true;
                }
                case 33: { // SwitchCommandRequest
                    Entities.Entity e = find(m.getFixed32(1));
                    if (e instanceof Entities.Switch) handler.onSwitchCommand((Entities.Switch) e, m.getBool(2));
                    return true;
                }
                case 54: { // SelectCommandRequest
                    Entities.Entity e = find(m.getFixed32(1));
                    if (e instanceof Entities.Select) {
                        String opt = m.getString(2);
                        if (((Entities.Select) e).has(opt)) handler.onSelectCommand((Entities.Select) e, opt);
                    }
                    return true;
                }
                case 62: { // ButtonCommandRequest
                    Entities.Entity e = find(m.getFixed32(1));
                    if (e instanceof Entities.Button) handler.onButtonPress((Entities.Button) e);
                    return true;
                }
                default:
                    // SubscribeLogs (28), SubscribeHomeassistantServices (34), SubscribeHomeAssistantStates (38),
                    // GetTimeResponse (37) and anything else: nothing to do.
                    return true;
            }
        }
    }
}
