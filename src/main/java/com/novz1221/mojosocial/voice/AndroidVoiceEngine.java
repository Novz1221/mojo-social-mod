package com.novz1221.mojosocial.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.novz1221.mojosocial.Config;
import com.novz1221.mojosocial.SocialApi;

import org.concentus.OpusApplication;
import org.concentus.OpusDecoder;
import org.concentus.OpusEncoder;
import org.concentus.OpusException;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * Voice engine untuk Android (Mojo/Pojav). Tanpa WebRTC: PCM javax.sound.sampled
 * (disiagakan Android Audio Shim) -> Opus murni Java (Concentus) -> UDP.
 * Presence/signaling memakai Firebase REST lewat {@link SocialApi}.
 */
public final class AndroidVoiceEngine implements VoiceEngine {

    private static final int SAMPLE_RATE = 48000;
    private static final int FRAME_SIZE = 960;             // 20 ms @ 48 kHz
    private static final int FRAME_BYTES = FRAME_SIZE * 2; // 1920 byte
    private static final int FRAME_MS = 20;
    private static final int STALE_MS = 15000;
    private static final long PRESENCE_INTERVAL_MS = 2000L;
    private static final long SPEAKING_THROTTLE_MS = 1000L;

    private static final Gson GSON = new Gson();
    private static final SocialApi.Callback NOOP = (json, error) -> { };

    private final SocialApi api;
    private final Config config;

    private volatile boolean running = false;
    private volatile boolean joined = false;
    private final AtomicBoolean muted = new AtomicBoolean(false);
    // status bicara ditulis thread capture, dipublikasikan thread presence (API SocialApi sinkron)
    private volatile Boolean desiredSpeaking = Boolean.FALSE;
    private boolean lastSpeakingSent = false; // hanya dipakai thread presence
    private long lastSpeakPut = 0L;           // hanya dipakai thread presence

    private volatile Listener listener;
    private volatile String username;
    private volatile String roomKey;
    private volatile String selfKey;
    private volatile byte[] selfNameBytes;
    private volatile String peersPath;
    private volatile String speakingRootPath;
    private volatile String speakingPath;
    private volatile String selfPresencePath;

    private volatile TargetDataLine micLine;
    private volatile SourceDataLine speakerLine;
    private volatile DatagramSocket socket;
    private volatile OpusEncoder encoder;
    private volatile int localPort;

    private volatile Thread captureThread;
    private volatile Thread receiveThread;
    private volatile Thread presenceThread;

    // username -> alamat UDP peer (dari Firebase)
    private final ConcurrentHashMap<String, InetSocketAddress> peers = new ConcurrentHashMap<>();
    // username -> decoder Opus masing-masing peer
    private final ConcurrentHashMap<String, OpusDecoder> decoders = new ConcurrentHashMap<>();
    // frame hasil decode yang belum dicampur pada tick ini
    private final ConcurrentHashMap<String, short[]> pendingFrames = new ConcurrentHashMap<>();
    // kunci Firebase -> username (dipakai untuk membaca status speaking)
    private final ConcurrentHashMap<String, String> keyToName = new ConcurrentHashMap<>();

    public AndroidVoiceEngine(SocialApi api, Config config) {
        this.api = api;
        this.config = config;
    }

    // ---------------------------------------------------------------- join / leave

    @Override
    public void join(String room, String username, Listener listener) throws Exception {
        if (joined) {
            return;
        }
        if (room == null || room.isEmpty()) {
            throw new Exception("Room voice tidak boleh kosong");
        }
        if (username == null || username.isEmpty()) {
            throw new Exception("Username tidak boleh kosong");
        }
        if (api == null || config == null) {
            throw new Exception("VoiceEngine belum terkonfigurasi");
        }

        this.username = username;
        this.listener = listener;
        this.roomKey = api.key(room);
        this.selfKey = api.key(username);
        this.selfNameBytes = username.getBytes(StandardCharsets.UTF_8);
        if (selfNameBytes.length > 255) {
            throw new Exception("Username terlalu panjang untuk paket voice");
        }
        this.peersPath = "voice/" + roomKey + "/peers";
        this.speakingRootPath = "voice/" + roomKey + "/speaking";
        this.speakingPath = speakingRootPath + "/" + selfKey;
        this.selfPresencePath = peersPath + "/" + selfKey;

        // Buka line audio 48 kHz, 16-bit, mono, signed, little-endian.
        AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
        int bufferBytes = FRAME_BYTES * 4;
        DataLine.Info micInfo = new DataLine.Info(TargetDataLine.class, format, bufferBytes);
        DataLine.Info spkInfo = new DataLine.Info(SourceDataLine.class, format, bufferBytes);

        if (!AudioSystem.isLineSupported(micInfo) || !AudioSystem.isLineSupported(spkInfo)) {
            fail("Audio tidak tersedia: pasang Android Audio Shim");
        }

        try {
            micLine = (TargetDataLine) AudioSystem.getLine(micInfo);
            micLine.open(format, bufferBytes);
            micLine.start();
            speakerLine = (SourceDataLine) AudioSystem.getLine(spkInfo);
            speakerLine.open(format, bufferBytes);
            speakerLine.start();
        } catch (LineUnavailableException | IllegalArgumentException e) {
            fail("Audio tidak tersedia: pasang Android Audio Shim (" + e.getMessage() + ")");
        }

        try {
            socket = new DatagramSocket(0);
            socket.setSoTimeout(20); // untuk tick mixing 20 ms di thread receive
            localPort = socket.getLocalPort();
        } catch (IOException e) {
            fail("Gagal membuka UDP socket: " + e.getMessage());
        }

        try {
            encoder = new OpusEncoder(48000, 1, OpusApplication.OPUS_APPLICATION_VOIP);
            encoder.setBitrate(32000);
            encoder.setComplexity(5);
            encoder.setUseVBR(true);
            encoder.setUseInbandFEC(true);
        } catch (OpusException e) {
            fail("Gagal menyiapkan encoder Opus: " + e.getMessage());
        }

        running = true;
        joined = true;

        // Daftarkan presence diri. Host lokal dari getLocalHost, fallback loopback.
        // Kirim objek Peer (bukan String): SocialApi sudah membungkus body dengan Gson.
        Peer self = new Peer(username, loopbackHost(), localPort, System.currentTimeMillis());
        api.put(selfPresencePath, self, NOOP);

        captureThread = new Thread(this::captureLoop, "mojo-voice-capture");
        receiveThread = new Thread(this::receiveLoop, "mojo-voice-receive");
        presenceThread = new Thread(this::presenceLoop, "mojo-voice-presence");
        for (Thread t : new Thread[] { captureThread, receiveThread, presenceThread }) {
            t.setDaemon(true);
            t.start();
        }

        Listener l = listener;
        if (l != null) {
            try {
                l.onJoined();
            } catch (Throwable ignored) {
                // listener tidak boleh menggagalkan join
            }
        }
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted.set(muted);
        // capture loop akan mengirim frame senyap dan menandai speaking=false.
    }

    @Override
    public void leave() {
        shutdown(true);
    }

    @Override
    public boolean isJoined() {
        return joined;
    }

    /** Gagal saat join: laporkan ke listener, bersihkan resource, lalu lempar. */
    private void fail(String message) throws Exception {
        reportError(listener, message);
        shutdown(false);
        throw new Exception(message);
    }

    /** Matikan semua thread, tutup line/socket, hapus presence, kosongkan state. */
    private void shutdown(boolean deletePresence) {
        running = false;
        joined = false;

        if (deletePresence && api != null) {
            // SocialApi sinkron: hapus di thread daemon agar leave() tidak mem-blok game.
            fireDelete(selfPresencePath);
            fireDelete(speakingPath);
        }

        interrupt(captureThread);
        interrupt(receiveThread);
        interrupt(presenceThread);
        joinThread(captureThread);
        joinThread(receiveThread);
        joinThread(presenceThread);

        closeLine(micLine);
        closeLine(speakerLine);
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }

        micLine = null;
        speakerLine = null;
        socket = null;
        encoder = null;
        captureThread = null;
        receiveThread = null;
        presenceThread = null;

        peers.clear();
        decoders.clear();
        pendingFrames.clear();
        keyToName.clear();
    }

    // ---------------------------------------------------------------- capture

    /** Baca PCM 20 ms, hitung RMS, encode Opus, kirim ke semua peer, update status bicara. */
    private void captureLoop() {
        OpusEncoder enc = encoder;
        DatagramSocket sock = socket;
        TargetDataLine in = micLine;
        Listener l = listener;
        if (enc == null || sock == null || in == null) {
            return;
        }

        byte[] pcmBytes = new byte[FRAME_BYTES];
        short[] pcm = new short[FRAME_SIZE];
        short[] silent = new short[FRAME_SIZE]; // frame senyap saat mute
        byte[] opus = new byte[FRAME_BYTES];

        while (running) {
            // Kumpulkan satu frame penuh (1920 byte).
            int off = 0;
            while (off < FRAME_BYTES && running) {
                int r;
                try {
                    r = in.read(pcmBytes, off, FRAME_BYTES - off);
                } catch (Exception e) {
                    if (!running) {
                        break;
                    }
                    reportError(l, "Gagal membaca mikrofon: " + e.getMessage());
                    continue;
                }
                if (r <= 0) {
                    break;
                }
                off += r;
            }
            if (!running) {
                break;
            }
            if (off < FRAME_BYTES) {
                continue;
            }

            // Byte little-endian -> short, sekaligus hitung RMS.
            double sum = 0.0;
            for (int i = 0; i < FRAME_SIZE; i++) {
                int v = (pcmBytes[i * 2] & 0xFF) | ((pcmBytes[i * 2 + 1] & 0xFF) << 8);
                pcm[i] = (short) v;
                sum += (double) pcm[i] * pcm[i];
            }
            double rms = Math.sqrt(sum / FRAME_SIZE);
            boolean speaking = !muted.get() && rms > speakingThreshold();

            // Saat mute tetap kirim frame Opus senyap agar peer tidak timeout.
            short[] frame = muted.get() ? silent : pcm;
            int len;
            try {
                len = enc.encode(frame, 0, FRAME_SIZE, opus, 0, opus.length);
            } catch (OpusException e) {
                reportError(l, "Gagal encode Opus: " + e.getMessage());
                continue;
            }
            if (len <= 0) {
                continue;
            }

            // Wire format: [1 byte panjang nama][nama UTF-8][payload Opus].
            byte[] payload = new byte[1 + selfNameBytes.length + len];
            payload[0] = (byte) selfNameBytes.length;
            System.arraycopy(selfNameBytes, 0, payload, 1, selfNameBytes.length);
            System.arraycopy(opus, 0, payload, 1 + selfNameBytes.length, len);
            DatagramPacket pkt = new DatagramPacket(payload, payload.length);
            for (InetSocketAddress addr : peers.values()) {
                try {
                    pkt.setAddress(addr.getAddress());
                    pkt.setPort(addr.getPort());
                    sock.send(pkt);
                } catch (Exception ignored) {
                    // peer bisa hilang kapan saja; abaikan paket gagal
                }
            }

            // Simpan status; publikasi ke Firebase dilakukan thread presence yang
            // berjalan tiap 2 detik (API SocialApi sinkron, jangan mem-blok capture).
            desiredSpeaking = speaking;
        }
    }

    // ---------------------------------------------------------------- receive

    /** Terima Opus per peer, campur/clip PCM, tulis ke speaker dengan volume config. */
    private void receiveLoop() {
        DatagramSocket sock = socket;
        SourceDataLine out = speakerLine;
        Listener l = listener;
        if (sock == null || out == null) {
            return;
        }

        byte[] recvBuf = new byte[2048];
        int[] mix = new int[FRAME_SIZE];
        byte[] pcmBytes = new byte[FRAME_BYTES];

        while (running) {
            // Kumpulkan paket yang tiba selama sekitar satu frame (20 ms).
            long start = System.currentTimeMillis();
            while (running) {
                try {
                    DatagramPacket pkt = new DatagramPacket(recvBuf, recvBuf.length);
                    sock.receive(pkt);
                    handlePacket(pkt);
                } catch (SocketTimeoutException e) {
                    break; // tidak ada paket, tetap tulis frame (bisa senyap)
                } catch (Exception e) {
                    if (!running) {
                        break;
                    }
                    reportError(l, "Gagal menerima UDP: " + e.getMessage());
                    break;
                }
                if (System.currentTimeMillis() - start >= FRAME_MS) {
                    break;
                }
            }
            if (!running) {
                break;
            }

            // Campur semua frame pending lalu kosongkan (tiap frame diputar sekali).
            Arrays.fill(mix, 0);
            for (short[] frame : pendingFrames.values()) {
                int n = Math.min(frame.length, FRAME_SIZE);
                for (int i = 0; i < n; i++) {
                    mix[i] += frame[i];
                }
            }
            pendingFrames.clear();

            float vol = clampPercent(config.volume) / 100.0f;
            for (int i = 0; i < FRAME_SIZE; i++) {
                int v = (int) (mix[i] * vol);
                if (v > 32767) {
                    v = 32767;
                } else if (v < -32768) {
                    v = -32768;
                }
                pcmBytes[i * 2] = (byte) (v & 0xFF);
                pcmBytes[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            }
            try {
                out.write(pcmBytes, 0, FRAME_BYTES);
            } catch (Exception e) {
                if (!running) {
                    break;
                }
                reportError(l, "Gagal menulis audio: " + e.getMessage());
            }
        }
    }

    /** Decode satu paket UDP dan simpan frame-nya untuk dicampur. JSON buruk diabaikan. */
    private void handlePacket(DatagramPacket pkt) {
        int off = pkt.getOffset();
        int len = pkt.getLength();
        if (len < 2) {
            return;
        }
        byte[] data = pkt.getData();
        int nameLen = data[off] & 0xFF;
        if (nameLen <= 0 || nameLen > len - 1) {
            return;
        }
        String name = new String(data, off + 1, nameLen, StandardCharsets.UTF_8);
        if (name.isEmpty() || name.equals(username)) {
            return; // jangan putar gema diri sendiri
        }
        int opusOff = off + 1 + nameLen;
        int opusLen = len - (1 + nameLen);
        if (opusLen <= 0) {
            return;
        }

        OpusDecoder dec = decoders.get(name);
        if (dec == null) {
            dec = newDecoder();
            if (dec == null) {
                return;
            }
            OpusDecoder prev = decoders.putIfAbsent(name, dec);
            if (prev != null) {
                dec = prev;
            }
        }

        short[] decoded = new short[FRAME_SIZE];
        try {
            dec.decode(data, opusOff, opusLen, decoded, 0, FRAME_SIZE, false);
        } catch (OpusException e) {
            return;
        }
        pendingFrames.put(name, decoded);
    }

    // ---------------------------------------------------------------- presence

    /** Tiap 2 detik: segarkan peer + alamat UDP, status bicara, dan buang peer stale. */
    private void presenceLoop() {
        Listener l = listener;
        while (running) {
            try {
                Thread.sleep(PRESENCE_INTERVAL_MS);
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
            }
            if (!running) {
                break;
            }
            refreshPeers(l);
            if (!running) {
                break;
            }
            refreshSpeaking(l);
            if (!running) {
                break;
            }
            flushSpeaking();
        }
    }

    /** Publikasikan status bicara ke Firebase, maksimal 1x per detik. */
    private void flushSpeaking() {
        Boolean d = desiredSpeaking;
        if (d == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastSpeakPut < SPEAKING_THROTTLE_MS) {
            return;
        }
        if (d != lastSpeakingSent) {
            lastSpeakingSent = d;
            api.put(speakingPath, d, NOOP);
        }
        lastSpeakPut = now;
    }

    private void refreshPeers(Listener l) {
        api.get(peersPath, (json, error) -> {
            if (!running || error != null || json == null) {
                return;
            }
            try {
                JsonElement el = parseElement(json);
                if (el == null || !el.isJsonObject()) {
                    return;
                }
                JsonObject obj = el.getAsJsonObject();
                long now = System.currentTimeMillis();
                Set<String> seen = new HashSet<>();

                for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                    try {
                        String k = e.getKey();
                        if (k.equals(selfKey)) {
                            continue;
                        }
                        Peer p = GSON.fromJson(e.getValue(), Peer.class);
                        if (p == null || p.u == null || p.u.isEmpty() || p.u.equals(username)) {
                            continue;
                        }
                        // Peserta tetap ditampilkan walau koneksi UDP langsung
                        // gagal; ini membuat daftar VC tidak hanya berisi diri sendiri.
                        seen.add(p.u);
                        if (p.host == null || p.host.isEmpty() || p.port <= 0 || p.port > 65535) {
                            continue;
                        }
                        if (now - p.ts > STALE_MS) {
                            fireDelete(peersPath + "/" + k); // peer basi
                            continue;
                        }
                        peers.put(p.u, new InetSocketAddress(InetAddress.getByName(p.host), p.port));
                        keyToName.put(k, p.u);
                        keyToName.put(selfKey, username);
                        decoders.computeIfAbsent(p.u, n -> newDecoder());
                    } catch (Exception ignored) {
                        // entri rusak: lewati, jangan sampai crash
                    }
                }

                // Buang peer yang sudah tidak ada di Firebase.
                for (String k : peers.keySet()) {
                    if (!seen.contains(k)) {
                        peers.remove(k);
                        decoders.remove(k);
                    }
                }

                if (l != null) {
                    try {
                        l.onRemoteCount(seen.size());
                        Set<String> participants = new HashSet<>(seen);
                        participants.add(username);
                        l.onParticipants(participants);
                    } catch (Throwable ignored) {
                        // callback listener tidak boleh mematikan thread
                    }
                }
            } catch (Exception ignored) {
                // respons tak terduga: abaikan
            }
        });
    }

    private void refreshSpeaking(Listener l) {
        api.get(speakingRootPath, (json, error) -> {
            if (!running || error != null || json == null) {
                return;
            }
            try {
                JsonElement el = parseElement(json);
                if (el == null || !el.isJsonObject()) {
                    return;
                }
                Set<String> speakers = new HashSet<>();
                for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                    try {
                        JsonElement v = e.getValue();
                        boolean on = v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()
                                && v.getAsBoolean();
                        if (!on && v.isJsonPrimitive()) {
                            String s = v.getAsString();
                            on = "true".equalsIgnoreCase(s) || "1".equals(s);
                        }
                        if (on) {
                            String name = keyToName.get(e.getKey());
                            speakers.add(name == null ? e.getKey() : name);
                        }
                    } catch (Exception ignored) {
                        // entri rusak: lewati
                    }
                }
                if (l != null) {
                    try {
                        l.onSpeaking(speakers);
                    } catch (Throwable ignored) {
                        // callback listener tidak boleh mematikan thread
                    }
                }
            } catch (Exception ignored) {
                // respons tak terduga: abaikan
            }
        });
    }

    // ---------------------------------------------------------------- util

    /** DELETE best effort di thread daemon, agar tidak mem-blok thread pemanggil. */
    private void fireDelete(String path) {
        if (path == null) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                api.delete(path, NOOP);
            } catch (Throwable ignored) {
                // best effort
            }
        }, "mojo-voice-delete");
        t.setDaemon(true);
        t.start();
    }

    private static JsonElement parseElement(Object json) {
        if (json instanceof JsonElement) {
            return (JsonElement) json;
        }
        return JsonParser.parseString(String.valueOf(json));
    }

    private static OpusDecoder newDecoder() {
        try {
            return new OpusDecoder(48000, 1);
        } catch (OpusException e) {
            return null;
        }
    }

    private double speakingThreshold() {
        // Sensitivitas tinggi = ambang RMS rendah.
        int s = clampPercent(config.micSensitivity);
        return 100.0 + (100 - s) * 30.0;
    }

    private static int clampPercent(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static String loopbackHost() {
        try {
            java.util.Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<InetAddress> addresses = ni.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (!address.isLoopbackAddress() && address instanceof java.net.Inet4Address) {
                        return address.getHostAddress();
                    }
                }
            }
            String h = InetAddress.getLocalHost().getHostAddress();
            return (h == null || h.isEmpty()) ? "127.0.0.1" : h;
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    private static void reportError(Listener l, String message) {
        if (l == null) {
            return;
        }
        try {
            l.onError(message);
        } catch (Throwable ignored) {
            // jangan biarkan listener mematikan thread
        }
    }

    private static void interrupt(Thread t) {
        if (t != null) {
            t.interrupt();
        }
    }

    private static void joinThread(Thread t) {
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(200);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeLine(Line line) {
        if (line != null) {
            try {
                if (line.isOpen()) {
                    line.close();
                }
            } catch (Throwable ignored) {
                // best effort
            }
        }
    }

    /** Body JSON untuk presence di Firebase. */
    public static final class Peer {
        public String u;
        public String host;
        public int port;
        public long ts;

        public Peer() {
        }

        public Peer(String u, String host, int port, long ts) {
            this.u = u;
            this.host = host;
            this.port = port;
            this.ts = ts;
        }
    }
}
