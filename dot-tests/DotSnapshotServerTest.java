import com.rosan.ruto.dot.DotSnapshotServer;
import java.net.*;
import java.net.http.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

public class DotSnapshotServerTest {
    static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
    public static void main(String[] args) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        byte[] frame = { (byte)0xff, (byte)0xd8, (byte)0xff, (byte)0xd9 };
        DotSnapshotServer server = new DotSnapshotServer(() -> calls.incrementAndGet() == 1 ? frame : null);
        URI uri = URI.create("http://127.0.0.1:" + server.port() + "/snapshot.jpg");
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        try (server) {
            check(server.remainingSeconds() <= 600 && server.remainingSeconds() >= 595, "ten-minute timer");
            check(server.token().matches("[a-f0-9]{48}"), "random token format");
            check(client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 401, "missing auth");
            check(client.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer wrong").GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 401, "wrong auth");
            check(client.send(HttpRequest.newBuilder(uri).method("POST", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 404, "no write endpoints");
            check(calls.get() == 0, "rejected requests never capture");
            HttpRequest request = HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + server.token()).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            check(response.statusCode() == 200 && Arrays.equals(response.body(), frame), "authorized frame");
            check(response.headers().firstValue("Cache-Control").orElse("").equals("no-store"), "private frame caching");
            check(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "no frame fallback");
        }
        check(!server.isActive(), "manual stop");
        AtomicInteger closed = new AtomicInteger();
        server.onClosed(closed::incrementAndGet);
        check(closed.get() == 1, "late listener observes an already closed server");
        try (var manual = new DotSnapshotServer(() -> frame, null, null, null, 0)) {
            manual.onClosed(closed::incrementAndGet);
            manual.close();
            manual.close();
            check(closed.get() == 2, "stop notifies the owner exactly once");
        }
        var stoppedRequest = HttpRequest.newBuilder(uri)
                .timeout(java.time.Duration.ofMillis(700))
                .header("Authorization", "Bearer " + server.token()).GET().build();
        try {
            check(client.send(stoppedRequest, HttpResponse.BodyHandlers.discarding()).statusCode() != 200,
                    "stopped share returned a frame");
        } catch (java.io.IOException expected) { }
        check(calls.get() == 2, "no capture after stop");
        AtomicInteger starts = new AtomicInteger(), notices = new AtomicInteger();
        try (var optIn = new DotSnapshotServer(() -> starts.get() > 0 ? frame : null,
                () -> { starts.compareAndSet(0, 1); return true; },
                () -> { starts.set(0); return true; }, notices::incrementAndGet, 0)) {
            check(optIn.remainingSeconds() == -1, "no timer for manual stop");
            var createUri = URI.create("http://127.0.0.1:" + optIn.port() + "/display");
            var readUri = createUri.resolve("/snapshot.jpg");
            var noAuth = HttpRequest.newBuilder(createUri).POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(noAuth, HttpResponse.BodyHandlers.discarding()).statusCode() == 401, "create auth");
            check(starts.get() == 0 && notices.get() == 0, "unapproved create and notice blocked");
            var auth = "Bearer " + optIn.token();
            var read = HttpRequest.newBuilder(readUri).header("Authorization", auth).GET().build();
            var create = HttpRequest.newBuilder(createUri).header("Authorization", auth)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(read, HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "read before create");
            for (int i = 0; i < 2; i++) check(client.send(create,
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "idempotent create");
            check(notices.get() == 0, "creation is not a read");
            for (int i = 0; i < 2; i++) check(client.send(read,
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "read after create");
            for (int i = 0; i < 20 && notices.get() == 0; i++) Thread.sleep(10);
            check(starts.get() == 1 && notices.get() == 1, "one display and one first-frame notice");
            var release = HttpRequest.newBuilder(createUri.resolve("/display/release"))
                    .header("Authorization", auth).POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(release, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "release");
            check(optIn.isActive() && client.send(read,
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "release does not disconnect");
            check(client.send(create, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "recreate");
            check(client.send(read, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "same link");
            check(notices.get() == 1, "no repeat alert");
        }
        AtomicInteger primaryReads = new AtomicInteger(), primaryNotices = new AtomicInteger();
        try (var twoScreens = new DotSnapshotServer(() -> null, null, null, null, 10,
                () -> { primaryReads.incrementAndGet(); return frame; }, primaryNotices::incrementAndGet)) {
            var main = URI.create("http://127.0.0.1:" + twoScreens.port() + "/main/snapshot.jpg");
            var sub = main.resolve("/snapshot.jpg");
            var authorization = "Bearer " + twoScreens.token();
            check(client.send(HttpRequest.newBuilder(main).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 401, "main requires auth");
            check(client.send(HttpRequest.newBuilder(sub).header("Authorization", authorization).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "no fallback to main");
            check(primaryReads.get() == 0 && primaryNotices.get() == 0, "main not touched by default");
            var explicit = HttpRequest.newBuilder(main).header("Authorization", authorization).GET().build();
            for (int i = 0; i < 2; i++) check(client.send(explicit,
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "explicit main read");
            for (int i = 0; i < 20 && primaryNotices.get() == 0; i++) Thread.sleep(10);
            check(primaryReads.get() == 2 && primaryNotices.get() == 1, "independent main notice");
        }
        AtomicInteger gestures = new AtomicInteger();
        byte[] largeFrame = {(byte)0xff, (byte)0xd8, 1, (byte)0xff, (byte)0xd9};
        try (var interactive = new DotSnapshotServer(() -> frame, null, null, null, 10,
                () -> frame, null, () -> largeFrame, (verb, x, y, ex, ey) -> {
                    if ("tap".equals(verb)) check(x == 10 && y == 20 && x == ex && y == ey, "tap coordinates");
                    if ("swipe".equals(verb)) check(x == 2 && y == 3 && ex == 30 && ey == 40, "swipe coordinates");
                    gestures.incrementAndGet();
                    return true;
                }, () -> "{\"nodes\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            var root = URI.create("http://127.0.0.1:" + interactive.port());
            var auth = "Bearer " + interactive.token();
            var tap = HttpRequest.newBuilder(root.resolve("/action/tap/10/20")).header("Authorization", auth)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(tap, HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "need observation");
            var mainFrame = client.send(HttpRequest.newBuilder(root.resolve("/main/snapshot.jpg"))
                    .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.discarding());
            check(mainFrame.headers().firstValue("X-Dot-Frame").isEmpty(), "main cannot grant a gesture");
            var secondary = client.send(HttpRequest.newBuilder(root.resolve("/snapshot/full.jpg"))
                    .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            check(Arrays.equals(secondary.body(), largeFrame), "detail frame");
            var id = secondary.headers().firstValue("X-Dot-Frame").orElseThrow();
            var allowedTap = HttpRequest.newBuilder(tap.uri()).header("Authorization", auth)
                    .header("X-Dot-Frame", id).POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(allowedTap, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "allow single tap");
            check(client.send(allowedTap, HttpResponse.BodyHandlers.discarding()).statusCode() == 409, "never replay tap");
            var smaller = client.send(HttpRequest.newBuilder(root.resolve("/snapshot.jpg"))
                    .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            check(Arrays.equals(smaller.body(), frame), "normal compressed frame");
            var unchanged = client.send(HttpRequest.newBuilder(root.resolve("/snapshot.jpg"))
                    .header("Authorization", auth)
                    .header("If-None-Match", smaller.headers().firstValue("ETag").orElseThrow()).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            check(unchanged.statusCode() == 304 && unchanged.body().length == 0, "skip identical image");
            var structured = client.send(HttpRequest.newBuilder(root.resolve("/nodes.json"))
                    .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.ofString());
            check(structured.statusCode() == 200 && structured.body().contains("nodes"), "text observation without image");

            var swipe = HttpRequest.newBuilder(root.resolve("/action/swipe/2/3/30/40")).header("Authorization", auth)
                    .header("X-Dot-Frame", structured.headers().firstValue("X-Dot-Frame").orElseThrow())
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            check(client.send(swipe, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "fresh swipe");
            check(gestures.get() == 2, "exactly two intended gestures");
        }
        var lastPreset = new java.util.concurrent.atomic.AtomicReference<String>();
        try (var adjustable = new DotSnapshotServer(() -> frame, null, null, null, 10,
                null, null, null, (kind, x, y, ex, ey) -> true, null, key -> {
                    lastPreset.set(key);
                    return true;
                })) {
            var root = URI.create("http://127.0.0.1:" + adjustable.port());
            var auth = "Bearer " + adjustable.token();
            var frameResponse = client.send(HttpRequest.newBuilder(root.resolve("/snapshot.jpg"))
                    .header("Authorization", auth).GET().build(), HttpResponse.BodyHandlers.discarding());
            var id = frameResponse.headers().firstValue("X-Dot-Frame").orElseThrow();
            var route = root.resolve("/display/preset/native-landscape");
            check(client.send(HttpRequest.newBuilder(route).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 401 && lastPreset.get() == null, "preset requires auth");
            check(client.send(HttpRequest.newBuilder(route).header("Authorization", auth).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200 && "native-landscape".equals(lastPreset.get()), "native preset");
            check(client.send(HttpRequest.newBuilder(root.resolve("/display/preset/1080-landscape")).header("Authorization", auth)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 404, "no fixed native size");
            check(client.send(HttpRequest.newBuilder(root.resolve("/action/tap/2/3")).header("Authorization", auth).header("X-Dot-Frame", id)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 409,
                    "preset change invalidates previously issued coordinates");
        }
        byte[] bundle = "{\"nodes_status\":\"no_nodes\",\"jpeg_base64\":\"/9j/2Q==\"}".getBytes();
        try (var combined = new DotSnapshotServer(() -> frame, null, null, null, 10,
                null, null, null, null, null, null, () -> bundle)) {
            var observationUri = URI.create("http://127.0.0.1:" + combined.port() + "/observe.json");
            var auth = "Bearer " + combined.token();
            check(client.send(HttpRequest.newBuilder(observationUri).GET().build(), HttpResponse.BodyHandlers.discarding())
                    .statusCode() == 401, "combined auth");
            var res = client.send(HttpRequest.newBuilder(observationUri).header("Authorization", auth).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            check(res.statusCode() == 200 && Arrays.equals(res.body(), bundle), "image with unavailable nodes");
            check(res.headers().firstValue("Content-Type").orElse("").startsWith("application/json"), "combined JSON");
            var conditional = client.send(HttpRequest.newBuilder(observationUri).header("Authorization", auth)
                    .header("If-None-Match", res.headers().firstValue("ETag").orElseThrow()).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            check(conditional.statusCode() == 304 && conditional.body().length == 0, "unchanged combined observation");
        }
        try (var local = new DotSnapshotServer(() -> frame)) {
            var removedRoute = URI.create("http://127.0.0.1:" + local.port() + "/ssh/enable");
            check(client.send(HttpRequest.newBuilder(removedRoute).header("Authorization", "Bearer " + local.token())
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 404, "legacy SSH route is absent");
        }
        String oldToken;
        try (var first = new DotSnapshotServer(() -> frame)) {
            oldToken = first.token();
            try (var transport = new DotSnapshotServer(() -> frame, null, null, null, 10, null, null,
                    null, null, null, null, null, oldToken)) {
                check(transport.token().equals(oldToken), "transport starts with same code");
            }
            check(first.token().equals(oldToken), "disconnecting transport leaves connection code unchanged");
        }
        try (var next = new DotSnapshotServer(() -> frame)) {
            check(!oldToken.equals(next.token()), "new share has a new connection code");
            var nextUri = URI.create("http://127.0.0.1:" + next.port() + "/snapshot.jpg");
            check(client.send(HttpRequest.newBuilder(nextUri).header("Authorization", "Bearer " + oldToken).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode() == 401, "new share rejects old code");
        }
        System.out.println("PASS: changing transport retains the code; a restarted share rejects the old code.");

        System.out.println("PASS: scoped screens, detail frame, single-use observations, tap/swipe and no main input.");
    }
}
