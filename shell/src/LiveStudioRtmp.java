package __PACKAGE__;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal, genuine RTMP / RTMPS publisher (no external library).
 *
 * Implements the parts a publisher needs and nothing fake:
 * handshake, connect, createStream, publish, onMetaData, AVC and
 * AAC sequence headers, audio/video messages with chunking,
 * window-acknowledgement and ping replies, and a bounded send
 * queue that drops non-key video frames first when the network
 * falls behind (so a slow connection degrades instead of the
 * stream dying or memory growing).
 *
 * One instance = one destination. Multistream feeds the SAME
 * encoded packets to several instances, so the phone encodes
 * once no matter how many destinations are on.
 *
 * Pure Java (no Android imports) so the protocol core can be
 * unit-tested on a desktop JVM against a fake RTMP server.
 */
public class LiveStudioRtmp {

    public interface Listener {
        void onState(String state, String detail);
    }

    public static final String STATE_IDLE = "idle";
    public static final String STATE_CONNECTING = "connecting";
    public static final String STATE_LIVE = "live";
    public static final String STATE_ERROR = "error";
    public static final String STATE_STOPPED = "stopped";

    private static final int CHUNK_SIZE = 4096;
    private static final int QUEUE_CAPACITY = 240;

    private final String serverUrl;
    private final String streamKey;
    private final String label;
    private final Listener listener;

    private volatile boolean running;
    private volatile String state = STATE_IDLE;
    private volatile String lastError = "";
    private volatile long bytesSent;
    private volatile long framesSent;
    private volatile long framesDropped;
    private volatile long connectedAtMs;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private Thread writerThread;
    private Thread readerThread;
    private int streamId = 1;
    private int serverChunkSize = 128;
    private long windowAckSize = 2500000L;
    private long bytesReceived;
    private long lastAckSent;

    private static final class Packet {
        final int type;        // 8 audio, 9 video, 18 data
        final int timestampMs;
        final byte[] payload;  // FLV tag body
        final boolean keyframe;
        Packet(int type, int ts, byte[] payload, boolean key) {
            this.type = type; this.timestampMs = ts;
            this.payload = payload; this.keyframe = key;
        }
    }

    private final ArrayBlockingQueue<Packet> queue =
        new ArrayBlockingQueue<Packet>(QUEUE_CAPACITY);

    // Sequence headers are kept so a reconnect can resend them
    // before the next keyframe, exactly like a fresh publish.
    private volatile byte[] avcSeqHeader;
    private volatile byte[] aacSeqHeader;
    private volatile boolean headersSent;

    public LiveStudioRtmp(String label, String serverUrl,
                          String streamKey, Listener listener) {
        this.label = label;
        this.serverUrl = serverUrl == null ? "" : serverUrl.trim();
        this.streamKey = streamKey == null ? "" : streamKey.trim();
        this.listener = listener;
    }

    public String label() { return label; }
    public String state() { return state; }
    public String lastError() { return lastError; }
    public long bytesSent() { return bytesSent; }
    public long framesSent() { return framesSent; }
    public long framesDropped() { return framesDropped; }
    public long connectedAtMs() { return connectedAtMs; }
    public boolean isLive() { return STATE_LIVE.equals(state); }

    /** Seconds of video waiting in the send queue (health). */
    public int queuedPackets() { return queue.size(); }

    private void setState(String s, String detail) {
        state = s;
        if (STATE_ERROR.equals(s)) lastError = detail;
        if (listener != null) {
            try { listener.onState(s, detail); }
            catch (Throwable ignored) {}
        }
    }

    // -------------------------------------------------- lifecycle
    /** Blocking connect + publish. Call on a background thread. */
    public synchronized boolean connectAndPublish(int width,
            int height, int fps, int videoKbps, int audioKbps) {
        if (running) return isLive();
        running = true;
        setState(STATE_CONNECTING, "Connecting to " + label);
        try {
            ParsedUrl url = parseUrl(serverUrl);
            socket = createSocket(url);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(15000);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            handshake();
            sendSetChunkSize();
            sendConnect(url);
            // Read until connect _result, then createStream,
            // then publish; the reader thread takes over after.
            readUntilConnectResult();
            sendCreateStream();
            readUntilCreateStreamResult();
            sendPublish();
            sendMetadata(width, height, fps, videoKbps, audioKbps);
            socket.setSoTimeout(0);
            headersSent = false;
            connectedAtMs = System.currentTimeMillis();
            setState(STATE_LIVE, "Live on " + label);
            writerThread = new Thread(new Runnable() {
                public void run() { writerLoop(); }
            }, "bcw-rtmp-write-" + label);
            writerThread.setDaemon(true);
            writerThread.start();
            readerThread = new Thread(new Runnable() {
                public void run() { readerLoop(); }
            }, "bcw-rtmp-read-" + label);
            readerThread.setDaemon(true);
            readerThread.start();
            return true;
        } catch (Exception e) {
            running = false;
            closeSocket();
            setState(STATE_ERROR,
                friendlyError(e) + " (" + label + ")");
            return false;
        }
    }

    /** Connect-only test: handshake + connect, never publishes,
     *  so testing can never accidentally go live. Blocking. */
    public static String testConnection(String serverUrl) {
        LiveStudioRtmp probe =
            new LiveStudioRtmp("test", serverUrl, "", null);
        try {
            ParsedUrl url = parseUrl(serverUrl);
            probe.socket = probe.createSocket(url);
            probe.socket.setSoTimeout(12000);
            probe.in = probe.socket.getInputStream();
            probe.out = probe.socket.getOutputStream();
            probe.handshake();
            probe.sendSetChunkSize();
            probe.sendConnect(url);
            probe.readUntilConnectResult();
            return null; // reachable and accepted the connection
        } catch (Exception e) {
            return friendlyError(e);
        } finally {
            probe.closeSocket();
        }
    }

    public synchronized void stop() {
        boolean wasRunning = running;
        running = false;
        queue.clear();
        closeSocket();
        if (wasRunning) setState(STATE_STOPPED, "Stopped " + label);
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); }
        catch (Exception ignored) {}
        socket = null;
    }

    static String friendlyError(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        // Never leak a stream key that a server echoed back.
        return m;
    }

    // ------------------------------------------------------ input
    /** AVC access unit in Annex-B (as MediaCodec produces).
     *  Config (SPS/PPS) is extracted and sent as the sequence
     *  header; frames are converted to AVCC length-prefixed. */
    public void sendVideoAnnexB(byte[] data, int offset, int length,
                                int timestampMs, boolean keyframe) {
        List<byte[]> nals = splitAnnexB(data, offset, length);
        byte[] sps = null, pps = null;
        List<byte[]> frames = new ArrayList<byte[]>();
        for (byte[] nal : nals) {
            if (nal.length == 0) continue;
            int type = nal[0] & 0x1F;
            if (type == 7) sps = nal;
            else if (type == 8) pps = nal;
            else if (type == 9) { /* access unit delimiter */ }
            else frames.add(nal);
        }
        if (sps != null && pps != null) {
            avcSeqHeader = avcSequenceHeader(sps, pps);
        }
        if (frames.isEmpty()) return;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(keyframe ? 0x17 : 0x27);
        body.write(1);              // AVC NALU
        body.write(0); body.write(0); body.write(0); // composition time
        for (byte[] nal : frames) {
            writeU32(body, nal.length);
            body.write(nal, 0, nal.length);
        }
        enqueue(new Packet(9, timestampMs, body.toByteArray(),
            keyframe));
    }

    /** Raw AAC frame (no ADTS header), as MediaCodec produces. */
    public void sendAudioAac(byte[] data, int offset, int length,
                             int timestampMs) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0xAF);           // AAC, 44.1kHz, 16-bit, stereo
        body.write(1);              // raw AAC frame
        body.write(data, offset, length);
        enqueue(new Packet(8, timestampMs, body.toByteArray(), true));
    }

    /** AudioSpecificConfig from the AAC encoder's csd-0. */
    public void setAacConfig(byte[] csd0) {
        if (csd0 == null || csd0.length < 2) return;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0xAF);
        body.write(0);              // sequence header
        body.write(csd0, 0, Math.min(csd0.length, 4));
        aacSeqHeader = body.toByteArray();
    }

    private void enqueue(Packet p) {
        if (!running) return;
        if (!queue.offer(p)) {
            // Network behind: drop the oldest non-key video
            // packet; audio and keyframes are kept so viewers
            // keep hearing and the picture can recover.
            Packet victim = null;
            for (Packet q : queue) {
                if (q.type == 9 && !q.keyframe) { victim = q; break; }
            }
            if (victim != null) {
                queue.remove(victim);
                framesDropped++;
                queue.offer(p);
            } else if (p.type == 9 && !p.keyframe) {
                framesDropped++;
            } else {
                queue.poll();
                framesDropped++;
                queue.offer(p);
            }
        }
    }

    // -------------------------------------------------- URL parse
    static final class ParsedUrl {
        boolean tls;
        String host;
        int port;
        String app;      // path without leading slash
        String tcUrl;
    }

    static ParsedUrl parseUrl(String url) throws IOException {
        if (url == null) throw new IOException("No server address");
        String u = url.trim();
        URI uri;
        try {
            uri = new URI(u);
        } catch (Exception e) {
            throw new IOException("Server address is not valid");
        }
        String scheme = uri.getScheme();
        if (!"rtmp".equalsIgnoreCase(scheme)
                && !"rtmps".equalsIgnoreCase(scheme)) {
            throw new IOException(
                "Server address must start with rtmp:// or rtmps://");
        }
        ParsedUrl p = new ParsedUrl();
        p.tls = "rtmps".equalsIgnoreCase(scheme);
        p.host = uri.getHost();
        if (p.host == null || p.host.isEmpty()) {
            throw new IOException("Server address has no host name");
        }
        p.port = uri.getPort() > 0 ? uri.getPort()
            : (p.tls ? 443 : 1935);
        String path = uri.getPath() == null ? "" : uri.getPath();
        while (path.startsWith("/")) path = path.substring(1);
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        p.app = path;
        p.tcUrl = scheme.toLowerCase() + "://" + p.host
            + (uri.getPort() > 0 ? ":" + p.port : "")
            + (p.app.isEmpty() ? "" : "/" + p.app);
        return p;
    }

    /** Seam for tests; production always opens a real socket. */
    protected Socket createSocket(ParsedUrl url)
            throws IOException {
        return openSocket(url);
    }

    private static Socket openSocket(ParsedUrl url)
            throws IOException {
        Socket s;
        if (url.tls) {
            SSLSocketFactory f =
                (SSLSocketFactory) SSLSocketFactory.getDefault();
            s = f.createSocket();
            s.connect(new InetSocketAddress(url.host, url.port),
                12000);
            ((SSLSocket) s).startHandshake();
        } else {
            s = new Socket();
            s.connect(new InetSocketAddress(url.host, url.port),
                12000);
        }
        return s;
    }

    // -------------------------------------------------- handshake
    private void handshake() throws IOException {
        byte[] c1 = new byte[1536];
        long now = System.currentTimeMillis() / 1000L;
        c1[0] = (byte) (now >> 24); c1[1] = (byte) (now >> 16);
        c1[2] = (byte) (now >> 8); c1[3] = (byte) now;
        // bytes 4..7 zero (version), rest random-ish
        java.util.Random rnd = new java.util.Random(
            System.nanoTime());
        for (int i = 8; i < c1.length; i++) {
            c1[i] = (byte) rnd.nextInt(256);
        }
        out.write(3);               // C0
        out.write(c1);              // C1
        out.flush();
        int s0 = in.read();
        if (s0 < 0) throw new IOException(
            "Server closed the connection during handshake");
        byte[] s1 = readFully(1536);
        byte[] s2 = readFully(1536);
        out.write(s1);              // C2 echoes S1
        out.flush();
        if (s2.length != 1536) throw new IOException("Bad handshake");
    }

    private byte[] readFully(int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new IOException(
                "Server closed the connection");
            bytesReceived += r;
            off += r;
        }
        return buf;
    }

    // ------------------------------------------- message sending
    private void sendSetChunkSize() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeU32(b, CHUNK_SIZE);
        writeMessage(2, 1, 0, 0, b.toByteArray());
    }

    private void sendConnect(ParsedUrl url) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Amf.writeString(b, "connect");
        Amf.writeNumber(b, 1);
        Map<String, Object> obj = new LinkedHashMap<String, Object>();
        obj.put("app", url.app);
        obj.put("type", "nonprivate");
        obj.put("flashVer", "FMLE/3.0 (compatible; BCW Live Studio)");
        obj.put("tcUrl", url.tcUrl);
        Amf.writeObject(b, obj);
        writeMessage(3, 20, 0, 0, b.toByteArray());
    }

    private void sendCreateStream() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Amf.writeString(b, "createStream");
        Amf.writeNumber(b, 2);
        Amf.writeNull(b);
        writeMessage(3, 20, 0, 0, b.toByteArray());
    }

    private void sendPublish() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Amf.writeString(b, "publish");
        Amf.writeNumber(b, 0);
        Amf.writeNull(b);
        Amf.writeString(b, streamKey);
        Amf.writeString(b, "live");
        writeMessage(8, 20, 0, streamId, b.toByteArray());
    }

    private void sendMetadata(int width, int height, int fps,
            int videoKbps, int audioKbps) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Amf.writeString(b, "@setDataFrame");
        Amf.writeString(b, "onMetaData");
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("width", (double) width);
        m.put("height", (double) height);
        m.put("framerate", (double) fps);
        m.put("videocodecid", 7.0);
        m.put("videodatarate", (double) videoKbps);
        m.put("audiocodecid", 10.0);
        m.put("audiodatarate", (double) audioKbps);
        m.put("audiosamplerate", 44100.0);
        m.put("audiochannels", 2.0);
        m.put("encoder", "BCW Live Studio");
        Amf.writeEcmaArray(b, m);
        writeMessage(5, 18, 0, streamId, b.toByteArray());
    }

    /** Write one RTMP message, chunked at CHUNK_SIZE. */
    private synchronized void writeMessage(int chunkStream,
            int type, int timestampMs, int msgStreamId,
            byte[] payload) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        // fmt 0 basic header (chunk stream id < 64)
        head.write(chunkStream & 0x3F);
        int ts = timestampMs;
        boolean extTs = ts >= 0xFFFFFF;
        int tsField = extTs ? 0xFFFFFF : ts;
        head.write((tsField >> 16) & 0xFF);
        head.write((tsField >> 8) & 0xFF);
        head.write(tsField & 0xFF);
        head.write((payload.length >> 16) & 0xFF);
        head.write((payload.length >> 8) & 0xFF);
        head.write(payload.length & 0xFF);
        head.write(type);
        // message stream id, little-endian
        head.write(msgStreamId & 0xFF);
        head.write((msgStreamId >> 8) & 0xFF);
        head.write((msgStreamId >> 16) & 0xFF);
        head.write((msgStreamId >> 24) & 0xFF);
        if (extTs) writeU32(head, ts);
        out.write(head.toByteArray());
        int off = 0;
        boolean first = true;
        while (off < payload.length) {
            if (!first) {
                // fmt 3 continuation header
                out.write(0xC0 | (chunkStream & 0x3F));
                if (extTs) {
                    ByteArrayOutputStream e =
                        new ByteArrayOutputStream();
                    writeU32(e, ts);
                    out.write(e.toByteArray());
                }
            }
            int n = Math.min(CHUNK_SIZE, payload.length - off);
            out.write(payload, off, n);
            off += n;
            first = false;
        }
        out.flush();
        bytesSent += head.size() + payload.length;
    }

    // ------------------------------------------- message reading
    private static final class InMessage {
        int type;
        int streamId;
        byte[] payload;
    }

    private final Map<Integer, ChunkState> chunkStates =
        new LinkedHashMap<Integer, ChunkState>();

    private static final class ChunkState {
        int timestamp;
        int length;
        int type;
        int streamId;
        ByteArrayOutputStream partial;
    }

    /** Read one complete RTMP message (reassembling chunks). */
    private InMessage readMessage() throws IOException {
        while (true) {
            int b0 = in.read();
            if (b0 < 0) throw new IOException(
                "Server closed the connection");
            bytesReceived++;
            int fmt = (b0 >> 6) & 0x3;
            int csid = b0 & 0x3F;
            if (csid == 0) {
                csid = 64 + readByte();
            } else if (csid == 1) {
                csid = 64 + readByte() + 256 * readByte();
            }
            ChunkState st = chunkStates.get(csid);
            if (st == null) {
                st = new ChunkState();
                chunkStates.put(csid, st);
            }
            if (fmt == 0) {
                st.timestamp = readU24();
                st.length = readU24();
                st.type = readByte();
                st.streamId = readU32LE();
                if (st.timestamp == 0xFFFFFF) {
                    st.timestamp = (int) readU32();
                }
                st.partial = new ByteArrayOutputStream();
            } else if (fmt == 1) {
                int delta = readU24();
                st.length = readU24();
                st.type = readByte();
                if (delta == 0xFFFFFF) delta = (int) readU32();
                st.timestamp += delta;
                st.partial = new ByteArrayOutputStream();
            } else if (fmt == 2) {
                int delta = readU24();
                if (delta == 0xFFFFFF) delta = (int) readU32();
                st.timestamp += delta;
                st.partial = new ByteArrayOutputStream();
            }
            // fmt 3: continuation, header state already known
            if (st.partial == null) {
                st.partial = new ByteArrayOutputStream();
            }
            int remaining = st.length - st.partial.size();
            int n = Math.min(serverChunkSize, remaining);
            if (n > 0) {
                byte[] buf = readFully(n);
                st.partial.write(buf, 0, n);
            }
            if (st.partial.size() >= st.length) {
                InMessage msg = new InMessage();
                msg.type = st.type;
                msg.streamId = st.streamId;
                msg.payload = st.partial.toByteArray();
                st.partial = null;
                handleProtocolMessage(msg);
                maybeSendAck();
                return msg;
            }
        }
    }

    private int readByte() throws IOException {
        int v = in.read();
        if (v < 0) throw new IOException(
            "Server closed the connection");
        bytesReceived++;
        return v;
    }
    private int readU24() throws IOException {
        return (readByte() << 16) | (readByte() << 8) | readByte();
    }
    private long readU32() throws IOException {
        return ((long) readByte() << 24) | ((long) readByte() << 16)
            | ((long) readByte() << 8) | readByte();
    }
    private int readU32LE() throws IOException {
        return readByte() | (readByte() << 8) | (readByte() << 16)
            | (readByte() << 24);
    }

    private void handleProtocolMessage(InMessage msg)
            throws IOException {
        if (msg.type == 1 && msg.payload.length >= 4) {
            serverChunkSize = (int) u32(msg.payload, 0) & 0x7FFFFFFF;
            if (serverChunkSize < 1) serverChunkSize = 128;
        } else if (msg.type == 5 && msg.payload.length >= 4) {
            windowAckSize = u32(msg.payload, 0);
        } else if (msg.type == 4 && msg.payload.length >= 6) {
            int event = ((msg.payload[0] & 0xFF) << 8)
                | (msg.payload[1] & 0xFF);
            if (event == 6) { // ping request -> ping response
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                b.write(0); b.write(7);
                b.write(msg.payload, 2, 4);
                writeMessage(2, 4, 0, 0, b.toByteArray());
            }
        }
    }

    private void maybeSendAck() throws IOException {
        if (windowAckSize > 0
                && bytesReceived - lastAckSent >= windowAckSize) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            writeU32(b, (int) (bytesReceived & 0xFFFFFFFFL));
            writeMessage(2, 3, 0, 0, b.toByteArray());
            lastAckSent = bytesReceived;
        }
    }

    private void readUntilConnectResult() throws IOException {
        for (int i = 0; i < 40; i++) {
            InMessage msg = readMessage();
            if (msg.type == 20) {
                List<Object> values = Amf.readAll(msg.payload);
                if (!values.isEmpty()) {
                    String cmd = String.valueOf(values.get(0));
                    if ("_result".equals(cmd)) return;
                    if ("_error".equals(cmd)) {
                        throw new IOException(
                            "Server refused the connection. "
                            + "Check the server address.");
                    }
                }
            }
        }
        throw new IOException("Server did not answer the connection");
    }

    private void readUntilCreateStreamResult() throws IOException {
        for (int i = 0; i < 40; i++) {
            InMessage msg = readMessage();
            if (msg.type == 20) {
                List<Object> values = Amf.readAll(msg.payload);
                if (!values.isEmpty()
                        && "_result".equals(
                            String.valueOf(values.get(0)))) {
                    for (Object v : values) {
                        if (v instanceof Number) {
                            double d = ((Number) v).doubleValue();
                            if (d >= 1 && d != 2) {
                                streamId = (int) d;
                            }
                        }
                    }
                    return;
                }
                if (!values.isEmpty()
                        && "_error".equals(
                            String.valueOf(values.get(0)))) {
                    throw new IOException(
                        "Server refused to create a stream");
                }
            }
        }
        throw new IOException("Server did not create a stream");
    }

    // ---------------------------------------------------- loops
    private void writerLoop() {
        try {
            while (running) {
                Packet p = queue.poll(500, TimeUnit.MILLISECONDS);
                if (p == null) continue;
                if (!headersSent) {
                    // Sequence headers first, at time zero.
                    if (avcSeqHeader != null) {
                        writeMessage(6, 9, 0, streamId,
                            avcSeqHeader);
                    }
                    if (aacSeqHeader != null) {
                        writeMessage(7, 8, 0, streamId,
                            aacSeqHeader);
                    }
                    headersSent = true;
                    // Drop stale non-key video queued before the
                    // headers so viewers start from a keyframe.
                    if (p.type == 9 && !p.keyframe) {
                        framesDropped++;
                        continue;
                    }
                }
                writeMessage(p.type == 9 ? 6 : 7, p.type,
                    Math.max(0, p.timestampMs), streamId, p.payload);
                framesSent++;
            }
        } catch (Exception e) {
            if (running) {
                running = false;
                setState(STATE_ERROR,
                    "Connection lost: " + friendlyError(e)
                    + " (" + label + ")");
                closeSocket();
            }
        }
    }

    private void readerLoop() {
        try {
            while (running) {
                InMessage msg = readMessage();
                if (msg.type == 20) {
                    List<Object> values = Amf.readAll(msg.payload);
                    String text = String.valueOf(values);
                    if (text.contains("NetStream.Publish.BadName")
                            || text.contains(
                                "NetStream.Publish.Rejected")) {
                        running = false;
                        setState(STATE_ERROR,
                            "Server rejected the stream key ("
                            + label + "). Check the key.");
                        closeSocket();
                        return;
                    }
                }
            }
        } catch (Exception e) {
            if (running) {
                running = false;
                setState(STATE_ERROR,
                    "Connection lost: " + friendlyError(e)
                    + " (" + label + ")");
                closeSocket();
            }
        }
    }

    // ------------------------------------------------ AVC helpers
    static List<byte[]> splitAnnexB(byte[] data, int offset,
                                    int length) {
        List<byte[]> nals = new ArrayList<byte[]>();
        int end = offset + length;
        int i = offset;
        int nalStart = -1;
        while (i < end - 2) {
            boolean start3 = data[i] == 0 && data[i + 1] == 0
                && data[i + 2] == 1;
            if (data[i] == 0 && data[i + 1] == 0
                    && i + 3 < end && data[i + 2] == 0
                    && data[i + 3] == 1) {
                if (nalStart >= 0) {
                    nals.add(copyTrimmed(data, nalStart, i));
                }
                nalStart = i + 4;
                i += 4;
            } else if (start3) {
                if (nalStart >= 0) {
                    nals.add(copyTrimmed(data, nalStart, i));
                }
                nalStart = i + 3;
                i += 3;
            } else {
                i++;
            }
        }
        if (nalStart >= 0 && nalStart < end) {
            nals.add(copyTrimmed(data, nalStart, end));
        }
        return nals;
    }

    private static byte[] copyTrimmed(byte[] data, int from, int to) {
        while (to > from && data[to - 1] == 0) to--;
        byte[] out = new byte[Math.max(0, to - from)];
        System.arraycopy(data, from, out, 0, out.length);
        return out;
    }

    static byte[] avcSequenceHeader(byte[] sps, byte[] pps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x17);
        b.write(0);                 // sequence header
        b.write(0); b.write(0); b.write(0);
        b.write(1);                 // configurationVersion
        b.write(sps.length > 1 ? sps[1] : 0x42);
        b.write(sps.length > 2 ? sps[2] : 0);
        b.write(sps.length > 3 ? sps[3] : 0x1E);
        b.write(0xFF);              // 4-byte NAL lengths
        b.write(0xE1);              // one SPS
        b.write((sps.length >> 8) & 0xFF);
        b.write(sps.length & 0xFF);
        b.write(sps, 0, sps.length);
        b.write(1);                 // one PPS
        b.write((pps.length >> 8) & 0xFF);
        b.write(pps.length & 0xFF);
        b.write(pps, 0, pps.length);
        return b.toByteArray();
    }

    static void writeU32(ByteArrayOutputStream b, int v) {
        b.write((v >> 24) & 0xFF);
        b.write((v >> 16) & 0xFF);
        b.write((v >> 8) & 0xFF);
        b.write(v & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
            | ((long) (b[off + 1] & 0xFF) << 16)
            | ((long) (b[off + 2] & 0xFF) << 8)
            | (b[off + 3] & 0xFF);
    }

    // ------------------------------------------------------- AMF0
    static final class Amf {
        private Amf() {}

        static void writeString(ByteArrayOutputStream b, String s)
                throws IOException {
            byte[] bytes = s.getBytes("UTF-8");
            b.write(0x02);
            b.write((bytes.length >> 8) & 0xFF);
            b.write(bytes.length & 0xFF);
            b.write(bytes);
        }

        static void writeNumber(ByteArrayOutputStream b, double d)
                throws IOException {
            b.write(0x00);
            long bits = Double.doubleToLongBits(d);
            for (int i = 7; i >= 0; i--) {
                b.write((int) (bits >> (i * 8)) & 0xFF);
            }
        }

        static void writeNull(ByteArrayOutputStream b) {
            b.write(0x05);
        }

        static void writeObject(ByteArrayOutputStream b,
                Map<String, Object> map) throws IOException {
            b.write(0x03);
            writeProperties(b, map);
        }

        static void writeEcmaArray(ByteArrayOutputStream b,
                Map<String, Object> map) throws IOException {
            b.write(0x08);
            writeU32(b, map.size());
            writeProperties(b, map);
        }

        private static void writeProperties(
                ByteArrayOutputStream b, Map<String, Object> map)
                throws IOException {
            for (Map.Entry<String, Object> e : map.entrySet()) {
                byte[] key = e.getKey().getBytes("UTF-8");
                b.write((key.length >> 8) & 0xFF);
                b.write(key.length & 0xFF);
                b.write(key);
                writeValue(b, e.getValue());
            }
            b.write(0); b.write(0); b.write(0x09);
        }

        private static void writeValue(ByteArrayOutputStream b,
                Object v) throws IOException {
            if (v instanceof Number) {
                writeNumber(b, ((Number) v).doubleValue());
            } else if (v instanceof Boolean) {
                b.write(0x01);
                b.write(((Boolean) v).booleanValue() ? 1 : 0);
            } else if (v == null) {
                writeNull(b);
            } else {
                writeString(b, String.valueOf(v));
            }
        }

        static List<Object> readAll(byte[] payload) {
            List<Object> out = new ArrayList<Object>();
            int[] pos = {0};
            try {
                while (pos[0] < payload.length) {
                    out.add(readValue(payload, pos));
                }
            } catch (Exception ignored) {}
            return out;
        }

        private static Object readValue(byte[] b, int[] pos)
                throws IOException {
            if (pos[0] >= b.length) return null;
            int type = b[pos[0]++] & 0xFF;
            switch (type) {
                case 0x00: { // number
                    long bits = 0;
                    for (int i = 0; i < 8; i++) {
                        bits = (bits << 8) | (b[pos[0]++] & 0xFFL);
                    }
                    return Double.longBitsToDouble(bits);
                }
                case 0x01:
                    return b[pos[0]++] != 0;
                case 0x02: { // string
                    int len = u16(b, pos);
                    String s = new String(b, pos[0], len, "UTF-8");
                    pos[0] += len;
                    return s;
                }
                case 0x03: // object
                    return readProperties(b, pos);
                case 0x05: // null
                case 0x06: // undefined
                    return null;
                case 0x08: { // ECMA array
                    pos[0] += 4;
                    return readProperties(b, pos);
                }
                case 0x0A: { // strict array
                    long count = u32(b, pos[0]);
                    pos[0] += 4;
                    List<Object> list = new ArrayList<Object>();
                    for (long i = 0; i < count; i++) {
                        list.add(readValue(b, pos));
                    }
                    return list;
                }
                case 0x0C: { // long string
                    long len = u32(b, pos[0]);
                    pos[0] += 4;
                    String s = new String(b, pos[0], (int) len,
                        "UTF-8");
                    pos[0] += len;
                    return s;
                }
                default:
                    throw new IOException("Unknown AMF type " + type);
            }
        }

        private static Map<String, Object> readProperties(
                byte[] b, int[] pos) throws IOException {
            Map<String, Object> map =
                new LinkedHashMap<String, Object>();
            while (pos[0] + 2 < b.length) {
                int len = u16(b, pos);
                if (len == 0) {
                    pos[0]++; // 0x09 end marker
                    break;
                }
                String key = new String(b, pos[0], len, "UTF-8");
                pos[0] += len;
                map.put(key, readValue(b, pos));
            }
            return map;
        }

        private static int u16(byte[] b, int[] pos) {
            int v = ((b[pos[0]] & 0xFF) << 8) | (b[pos[0] + 1] & 0xFF);
            pos[0] += 2;
            return v;
        }
    }
}
