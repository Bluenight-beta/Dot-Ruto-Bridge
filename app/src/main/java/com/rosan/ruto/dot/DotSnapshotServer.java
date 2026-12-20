package com.rosan.ruto.dot;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Opt-in localhost server. Only explicitly supplied callbacks are exposed. */
public final class DotSnapshotServer implements AutoCloseable {
    // The session supplies a fixed, client-safe rejection. Never expose arbitrary exception text.
    static class Rejection extends RuntimeException {
        Rejection(String reason) { super(reason); }
    }
    public interface Snapshot { byte[] capture() throws Exception; }
    public interface Creator { boolean create() throws Exception; }
    public interface Preset { boolean select(String key) throws Exception; }
    public interface Gesture { boolean run(String kind, int x, int y, int endX, int endY) throws Exception; }
    private static final Pattern ACTION = Pattern.compile(
            "POST /action/(tap|swipe)/([0-9]{1,5})/([0-9]{1,5})(?:/([0-9]{1,5})/([0-9]{1,5}))? HTTP/1\\.1");
    private final Gesture gesture;
    private final Snapshot fullSnapshot;
    private final Snapshot nodes;
    private final Snapshot observation;
    private String recentFrame;
    private long recentTime;
    private static final Pattern PRESET = Pattern.compile("POST /display/preset/((?:720|native)-(?:portrait|landscape)) HTTP/1\\.1");
    private final Preset preset;
    private final Creator creator;
    private final Creator releaser;
    private final Runnable onConnected;
    private final Snapshot mainSnapshot;
    private final Runnable onMainConnected;
    private boolean mainNotified;
    private boolean notified;
    private final ServerSocket listener;
    private final String token;
    private final byte[] authorization;
    private final LongSupplier elapsedNanos;
    private final long deadline;
    private final Supplier<Runnable> access;
    private volatile boolean open = true;
    private Socket client;
    private Runnable onClosed;

    public DotSnapshotServer(Snapshot snapshot) throws IOException { this(snapshot, null, null); }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Runnable onConnected) throws IOException {
        this(snapshot, creator, null, onConnected, 10);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, null, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected, null, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected,
                             Snapshot fullSnapshot, Gesture gesture) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected,
                             Snapshot fullSnapshot, Gesture gesture, Snapshot nodes) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, nodes, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected,
                             Snapshot fullSnapshot, Gesture gesture, Snapshot nodes, Preset preset) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, nodes, preset, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected,
                             Snapshot fullSnapshot, Gesture gesture, Snapshot nodes, Preset preset,
                             Snapshot observation) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, nodes, preset, observation, null);
    }

    public DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                             Runnable onConnected, int durationMinutes,
                             Snapshot mainSnapshot, Runnable onMainConnected,
                             Snapshot fullSnapshot, Gesture gesture, Snapshot nodes, Preset preset,
                             Snapshot observation, String sessionToken) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, nodes, preset, observation, sessionToken, System::nanoTime);
    }

    // Android supplies a monotonic clock that also advances during deep sleep.
    DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                      Runnable onConnected, int durationMinutes,
                      Snapshot mainSnapshot, Runnable onMainConnected,
                      Snapshot fullSnapshot, Gesture gesture, Snapshot nodes, Preset preset,
                      Snapshot observation, String sessionToken, LongSupplier elapsedNanos) throws IOException {
        this(snapshot, creator, releaser, onConnected, durationMinutes, mainSnapshot, onMainConnected,
                fullSnapshot, gesture, nodes, preset, observation, sessionToken, elapsedNanos, () -> () -> {});
    }

    DotSnapshotServer(Snapshot snapshot, Creator creator, Creator releaser,
                      Runnable onConnected, int durationMinutes,
                      Snapshot mainSnapshot, Runnable onMainConnected,
                      Snapshot fullSnapshot, Gesture gesture, Snapshot nodes, Preset preset,
                      Snapshot observation, String sessionToken, LongSupplier elapsedNanos,
                      Supplier<Runnable> access) throws IOException {
        this.access = access;
        this.elapsedNanos = elapsedNanos;
        this.observation = observation;
        this.preset = preset;
        this.nodes = nodes;
        this.fullSnapshot = fullSnapshot;
        this.gesture = gesture;
        if (durationMinutes < 0) throw new IllegalArgumentException("durationMinutes");
        this.mainSnapshot = mainSnapshot;
        this.onMainConnected = onMainConnected;
        this.releaser = releaser;
        this.creator = creator;
        this.onConnected = onConnected;
        byte[] nonce = new byte[24];
        new SecureRandom().nextBytes(nonce);
        StringBuilder hex = new StringBuilder(48);
        for (byte value : nonce) hex.append(Character.forDigit((value >>> 4) & 15, 16))
                .append(Character.forDigit(value & 15, 16));
        if (sessionToken != null && !sessionToken.matches("[0-9a-f]{48}"))
            throw new IllegalArgumentException("Invalid session token");
        token = sessionToken == null ? hex.toString() : sessionToken;
        authorization = ascii("Bearer " + token);
        listener = new ServerSocket();
        listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}), 0), 1);
        deadline = durationMinutes == 0 ? 0 : elapsedNanos.getAsLong() + TimeUnit.MINUTES.toNanos(durationMinutes);
        Thread worker = new Thread(() -> serve(snapshot), "DotSnapshot");
        worker.setDaemon(true);
        worker.start();
    }

    public int port() { return listener.getLocalPort(); }
    public String token() { return token; }
    public long remainingSeconds() {
        if (!open) return 0;
        if (deadline == 0) return -1;
        long left = deadline - elapsedNanos.getAsLong();
        return left <= 0 ? 0 : (left + 999_999_999L) / 1_000_000_000L;
    }
    public boolean isActive() { return open && (deadline == 0 || elapsedNanos.getAsLong() - deadline < 0); }

    private void serve(Snapshot snapshot) {
        try {
            while (isActive()) {
                Socket next;
                if (deadline != 0) {
                    long timeout = TimeUnit.NANOSECONDS.toMillis(deadline - elapsedNanos.getAsLong());
                    listener.setSoTimeout((int) Math.max(1, Math.min(Integer.MAX_VALUE, timeout)));
                }
                try { next = listener.accept(); }
                catch (SocketTimeoutException ignored) { continue; }
                try (Socket connection = next) {
                    synchronized (this) {
                        if (!isActive()) break;
                        client = connection;
                    }
                    connection.setSoTimeout(1000);
                    try {
                        handle(connection, snapshot);
                    } catch (Rejection rejected) {
                        if (isActive()) respond(connection, "409 Conflict", "text/plain", ascii(rejected.getMessage()));
                    }
                } catch (IOException ignored) {
                    // A failed or closed client must not abort the entire share.
                } finally {
                    synchronized (this) { client = null; }
                }
            }
        } catch (IOException ignored) {
            // Listener closed.
        } finally { close(); }
    }

    private void handle(Socket socket, Snapshot snapshot) throws IOException {
        Runnable checkAccess = access.get();
        BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
        long headersDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        String request = line(input, headersDeadline);
        boolean wantsDisplay = "POST /display HTTP/1.1".equals(request);
        boolean wantsRelease = "POST /display/release HTTP/1.1".equals(request);
        if (request == null) return;
        Matcher action = ACTION.matcher(request);
        boolean wantsAction = action.matches();
        Matcher selectedPreset = PRESET.matcher(request);
        boolean wantsPreset = selectedPreset.matches();
        boolean wantsObservation = "GET /observe.json HTTP/1.1".equals(request);
        boolean wantsNodes = "GET /nodes.json HTTP/1.1".equals(request);
        boolean wantsFull = "GET /snapshot/full.jpg HTTP/1.1".equals(request);
        boolean wantsMain = "GET /main/snapshot.jpg HTTP/1.1".equals(request);
        if ((!wantsDisplay && !wantsRelease && !wantsPreset && !wantsMain && !wantsFull && !wantsNodes && !wantsObservation && !wantsAction && !"GET /snapshot.jpg HTTP/1.1".equals(request)) ||
                (wantsAction && gesture == null) || (wantsFull && fullSnapshot == null) ||
                (wantsNodes && nodes == null) || (wantsObservation && observation == null) ||
                (wantsMain && mainSnapshot == null) ||
                (wantsDisplay && creator == null) || (wantsRelease && releaser == null) || (wantsPreset && preset == null)) {
            respond(socket, "404 Not Found", "text/plain", ascii("Not found"));
            return;
        }
        String auth = null;
        String frameHeader = null;
        String previousTag = null;
        boolean bodyRequested = false;
        boolean complete = false;
        for (int count = 0; count < 24; count++) {
            String field = line(input, headersDeadline);
            if (field == null) return;
            if (field.isEmpty()) { complete = true; break; }
            int colon = field.indexOf(':');
            if (colon <= 0) return;
            String name = field.substring(0, colon);
            String value = field.substring(colon + 1).trim();
            if (name.equalsIgnoreCase("Transfer-Encoding") ||
                    (name.equalsIgnoreCase("Content-Length") && !"0".equals(value))) bodyRequested = true;
            if (name.equalsIgnoreCase("If-None-Match")) {
                if (previousTag != null) return;
                previousTag = value;
            }
            if (name.equalsIgnoreCase("X-Dot-Frame")) {
                if (frameHeader != null) return;
                frameHeader = value;
            }
            if (name.equalsIgnoreCase("Authorization")) {
                if (auth != null) return;
                auth = field.substring(colon + 1).trim();
            }
        }
        if (!complete || !isActive()) return;
        if (auth == null || !MessageDigest.isEqual(authorization, ascii(auth))) {
            respond(socket, "401 Unauthorized", "text/plain", ascii("Unauthorized"));
            return;
        }
        if (bodyRequested) {
            respond(socket, "400 Bad Request", "text/plain", ascii("Request body not accepted"));
            return;
        }
        checkAccess.run();
        if (wantsAction) {
            boolean swipe = "swipe".equals(action.group(1));
            if (swipe != (action.group(4) != null)) {
                respond(socket, "400 Bad Request", "text/plain", ascii("Bad coordinates"));
                return;
            }
            if (recentFrame == null || !recentFrame.equals(frameHeader)) {
                respond(socket, "409 Conflict", "text/plain", ascii("FRAME_INVALID: Read a fresh secondary frame first."));
                return;
            }
            recentFrame = null;
            if (elapsedNanos.getAsLong() - recentTime >= TimeUnit.SECONDS.toNanos(30)) {
                respond(socket, "409 Conflict", "text/plain", ascii("FRAME_EXPIRED: Read a fresh secondary frame."));
                return;
            }
            int x = Integer.parseInt(action.group(2)), y = Integer.parseInt(action.group(3));
            int endX = swipe ? Integer.parseInt(action.group(4)) : x;
            int endY = swipe ? Integer.parseInt(action.group(5)) : y;
            boolean accepted;
            try { accepted = gesture.run(action.group(1), x, y, endX, endY); }
            catch (Rejection rejected) { throw rejected; }
            catch (Exception ignored) { accepted = false; }
            if (isActive()) respond(socket, accepted ? "200 OK" : "409 Conflict", "text/plain",
                    ascii(accepted ? "Input accepted; read the secondary frame again to verify outcome."
                            : "Input was not confirmed; read the secondary frame before deciding what to do."));
            return;
        }
        recentFrame = null;
        if (wantsPreset) {
            boolean changed;
            try { changed = preset.select(selectedPreset.group(1)); }
            catch (Rejection rejected) { throw rejected; }
            catch (Exception ignored) { changed = false; }
            if (isActive()) respond(socket, changed ? "200 OK" : "409 Conflict", "text/plain",
                    ascii(changed ? "Dot display preset selected; read a fresh frame." :
                            "Cannot change the Dot display preset. Close its native preview and retry."));
            return;
        }
        if (wantsDisplay || wantsRelease) {
            boolean done;
            try { done = (wantsRelease ? releaser : creator).create(); }
            catch (Rejection rejected) { throw rejected; }
            catch (Exception ignored) { done = false; }
            if (isActive()) respond(socket, done ? "200 OK" : "409 Conflict", "text/plain",
                    ascii(done ? (wantsRelease ? "Dot display released" : "Dot display ready") : "Dot display unavailable"));
            return;
        }
        byte[] frame;
        try { frame = (wantsMain ? mainSnapshot : wantsFull ? fullSnapshot : wantsNodes ? nodes : wantsObservation ? observation : snapshot).capture(); }
        catch (Rejection rejected) { throw rejected; }
        catch (Exception ignored) { frame = null; }
        if (!isActive()) return;
        if (frame == null || frame.length == 0 || frame.length > 4_000_000) {
            respond(socket, "409 Conflict", "text/plain", ascii(wantsNodes ? "No accessible nodes on the selected secondary display" : "Selected display unavailable"));
            return;
        }
        String type = (wantsNodes || wantsObservation) ? "application/json; charset=utf-8" : "image/jpeg";
        String scope = wantsMain ? "m" : wantsNodes ? "n" : wantsObservation ? "o" : wantsFull ? "f" : "s";
        String tag = responseTag(scope, frame);
        checkAccess.run();
        boolean unchanged = tag.equals(previousTag);
        String headers = "ETag: " + tag + "\r\n";
        if (!wantsMain && gesture != null) {
            String frameId = UUID.randomUUID().toString();
            headers += "X-Dot-Frame: " + frameId + "\r\n";
            respond(socket, unchanged ? "304 Not Modified" : "200 OK", type,
                    unchanged ? new byte[0] : frame, headers);
            recentFrame = frameId;
            recentTime = elapsedNanos.getAsLong();
        } else respond(socket, unchanged ? "304 Not Modified" : "200 OK", type,
                unchanged ? new byte[0] : frame, headers);
        if (wantsMain) {
            if (!mainNotified && isActive()) {
                mainNotified = true;
                if (onMainConnected != null) try { onMainConnected.run(); } catch (RuntimeException ignored) { }
            }
            return;
        }
        if (!notified && isActive()) {
            notified = true;
            if (onConnected != null) try { onConnected.run(); } catch (RuntimeException ignored) { }
        }
    }

    private static String line(InputStream input, long deadline) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < 1024 && System.nanoTime() - deadline < 0; i++) {
            int value = input.read();
            if (value < 0) return null;
            if (value == '\r') {
                return input.read() == '\n' ? new String(bytes.toByteArray(), StandardCharsets.US_ASCII) : null;
            }
            if (value < 32 && value != '\t' || value > 126) return null;
            bytes.write(value);
        }
        return null;
    }

    private String responseTag(String scope, byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(authorization); // Do not correlate captures across share sessions.
            digest.update(ascii(scope));
            StringBuilder out = new StringBuilder("\"");
            for (byte b : digest.digest(bytes)) out.append(Character.forDigit((b >>> 4) & 15, 16))
                    .append(Character.forDigit(b & 15, 16));
            return out.append('"').toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }

    private static void respond(Socket socket, String status, String type, byte[] body) throws IOException {
        respond(socket, status, type, body, "");
    }

    private static void respond(Socket socket, String status, String type, byte[] body, String headers) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(ascii("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " +
                body.length + "\r\n" + headers + "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"));
        out.write(body);
        out.flush();
    }

    public void onClosed(Runnable callback) {
        synchronized (this) {
            if (open) {
                onClosed = callback;
                return;
            }
        }
        callback.run();
    }

    @Override public void close() {
        Runnable callback;
        Socket current;
        synchronized (this) {
            if (!open) return;
            open = false;
            current = client;
            callback = onClosed;
            onClosed = null;
        }
        try { listener.close(); } catch (IOException ignored) {}
        if (current != null) try { current.close(); } catch (IOException ignored) {}
        if (callback != null) callback.run();
    }
}
