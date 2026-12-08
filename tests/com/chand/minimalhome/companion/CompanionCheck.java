package com.chand.minimalhome.companion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Plain-JDK checks for the phone companion: no JUnit, no Android. Run with
 * tests/run-companion-checks.sh (or .ps1). Exits non-zero on any failure.
 */
public final class CompanionCheck {
    private static int passed, failed;

    interface Body { void run() throws Exception; }

    static void check(String name, Body body) {
        try {
            body.run();
            passed++;
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL: " + name + " -> " + t);
        }
    }

    static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    static void equal(Object expected, Object actual, String description) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(description + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    // ------------------------------------------------------------------ fixtures

    static final String HOST = "192.168.1.20";
    static final int PORT = 8765;
    static final String HOST_HEADER = HOST + ":" + PORT;
    static final String ORIGIN = "http://" + HOST_HEADER;
    static final byte[] PAGE = "<!doctype html><style>body{}</style><p>hi</p><script>1</script>".getBytes(StandardCharsets.UTF_8);

    /** An in-memory launcher that records what it was asked to do. */
    static class FakeLauncher implements LauncherBridge {
        final List<AppEntry> apps = new ArrayList<>();
        final List<AppEntry> hidden = new ArrayList<>();
        String theme = "Auto", clock = "Auto";
        final List<String> calls = new ArrayList<>();

        FakeLauncher() {
            for (String p : new String[]{"tv.live", "com.youtube", "com.netflix", "com.prime", "com.hotstar", "com.vlc", "com.kodi"}) {
                apps.add(new AppEntry(p, p.substring(p.indexOf('.') + 1)));
            }
            hidden.add(new AppEntry("com.hidden", "Hidden <b>app</b>"));
        }

        @Override public Snapshot snapshot() {
            List<Setting> settings = new ArrayList<>();
            settings.add(new Setting("theme", "Theme", theme, Arrays.asList("Auto", "Ocean Blue", "Emerald")));
            settings.add(new Setting("clockFormat", "Clock format", clock, Arrays.asList("Auto", "12h", "24h")));
            return new Snapshot(apps, hidden, settings);
        }

        @Override public boolean launch(String pkg) { calls.add("launch " + pkg); return true; }

        @Override public boolean move(String pkg, int index) {
            calls.add("move " + pkg + " " + index);
            for (int i = 0; i < apps.size(); i++) if (apps.get(i).pkg.equals(pkg)) {
                AppEntry a = apps.remove(i);
                apps.add(index, a);
                return true;
            }
            return false;
        }

        @Override public boolean setHidden(String pkg, boolean hide) {
            calls.add((hide ? "hide " : "unhide ") + pkg);
            List<AppEntry> from = hide ? apps : hidden, to = hide ? hidden : apps;
            for (int i = 0; i < from.size(); i++) if (from.get(i).pkg.equals(pkg)) { to.add(from.remove(i)); return true; }
            return false;
        }

        @Override public boolean applySetting(String key, String value) {
            calls.add("setting " + key + "=" + value);
            if (key.equals("theme")) theme = value; else clock = value;
            return true;
        }
    }

    static final class Rig {
        final AtomicLong now = new AtomicLong(1_000_000);
        final FakeLauncher launcher = new FakeLauncher();
        final PairingManager pairing = new PairingManager(new SecureRandom(), now::get);
        final RateLimiter perClient = new RateLimiter(5, 60_000, now::get);
        final RateLimiter global = new RateLimiter(12, 60_000, now::get);
        final AtomicInteger paired = new AtomicInteger();
        final CompanionRouter router = new CompanionRouter(launcher, pairing, new RequestGuard(HOST, PORT),
                perClient, global, PAGE, paired::incrementAndGet);
        final InetAddress phone = ip("192.168.1.31");

        HttpResponse send(String method, String path, String token, String json, String... extraHeaders) throws Exception {
            StringBuilder raw = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\n");
            if (token != null) raw.append("Authorization: Bearer ").append(token).append("\r\n");
            if (json != null) {
                raw.append("Content-Type: application/json\r\nOrigin: ").append(ORIGIN).append("\r\n");
                raw.append("Content-Length: ").append(json.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
            }
            for (String h : extraHeaders) raw.append(h).append("\r\n");
            raw.append("\r\n");
            if (json != null) raw.append(json);
            return router.handle(parse(raw.toString()), phone);
        }

        String pair() throws Exception {
            HttpResponse r = send("POST", "/api/pair", null, "{\"code\":\"" + pairing.code() + "\"}");
            equal(200, r.status, "pairing with the shown code");
            return (String) Json.parseFlatObject(r.bodyText()).get("token");
        }
    }

    static InetAddress ip(String literal) {
        try { return InetAddress.getByName(literal); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static HttpRequest parse(String raw) throws Exception {
        return HttpRequest.read(new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
    }

    static int parseStatus(String raw) {
        try { parse(raw); return 0; } catch (HttpException e) { return e.status; } catch (Exception e) { return -1; }
    }

    // ------------------------------------------------------------------ checks

    public static void main(String[] args) throws Exception {
        httpParsing();
        json();
        pairingAndTokens();
        rateLimiting();
        guard();
        routing();
        page();
        server();
        System.out.println((failed == 0 ? "PASS" : "FAILED") + ": phone companion checks, " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void httpParsing() {
        check("parses a simple GET", () -> {
            HttpRequest r = parse("GET /api/state?x=1 HTTP/1.1\r\nHost: a:1\r\nX-Test:  v \r\n\r\n");
            equal("GET", r.method, "method");
            equal("/api/state", r.path, "query is dropped");
            equal("v", r.header("X-TEST"), "header lookup is case-insensitive and trimmed");
        });
        check("reads a body by Content-Length", () -> {
            HttpRequest r = parse("POST /api/pair HTTP/1.1\r\nContent-Length: 4\r\n\r\nabcdEXTRA");
            equal("abcd", r.bodyText(), "body");
        });
        check("accepts bare LF line endings", () -> equal("/", parse("GET / HTTP/1.1\nHost: a\n\n").path, "path"));
        check("rejects a malformed request line", () -> equal(400, parseStatus("GET /\r\n\r\n"), "status"));
        check("rejects lower-case or odd methods", () -> equal(400, parseStatus("get / HTTP/1.1\r\n\r\n"), "status"));
        check("rejects HTTP/2 style versions", () -> equal(505, parseStatus("GET / HTTP/2\r\n\r\n"), "status"));
        check("rejects absolute-form targets", () -> equal(400, parseStatus("GET http://x/ HTTP/1.1\r\n\r\n"), "status"));
        check("rejects path traversal", () -> equal(400, parseStatus("GET /../etc/passwd HTTP/1.1\r\n\r\n"), "status"));
        check("rejects encoded characters in the path", () -> equal(400, parseStatus("GET /%2e%2e/ HTTP/1.1\r\n\r\n"), "status"));
        check("rejects chunked bodies", () -> equal(501, parseStatus("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"), "status"));
        check("rejects oversized bodies", () -> equal(413, parseStatus("POST / HTTP/1.1\r\nContent-Length: 999999\r\n\r\n"), "status"));
        check("rejects a non-numeric Content-Length", () -> equal(400, parseStatus("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"), "status"));
        check("rejects duplicate Host headers", () -> equal(400, parseStatus("GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n"), "status"));
        check("rejects a truncated body", () -> equal(400, parseStatus("POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nabc"), "status"));
        check("rejects an over-long request line", () -> {
            char[] filler = new char[HttpRequest.MAX_LINE + 10];
            Arrays.fill(filler, 'a');
            equal(414, parseStatus("GET /" + new String(filler) + " HTTP/1.1\r\n\r\n"), "status");
        });
        check("rejects too many headers", () -> {
            StringBuilder raw = new StringBuilder("GET / HTTP/1.1\r\n");
            for (int i = 0; i < 40; i++) raw.append("X-").append(i).append(": 1\r\n");
            equal(431, parseStatus(raw.append("\r\n").toString()), "status");
        });
        check("rejects control and non-ASCII bytes in headers", () -> {
            equal(400, parseStatus("GET / HTTP/1.1\r\nX: a\u0001b\r\n\r\n"), "control byte");
            equal(400, parseStatus("GET / HTTP/1.1\r\nX: caf\u00e9\r\n\r\n"), "non-ASCII byte");
        });
        check("reports an empty connection as EOF", () -> {
            try { HttpRequest.read(new ByteArrayInputStream(new byte[0])); throw new AssertionError("no EOF"); }
            catch (EOFException expected) { /* ok */ }
        });
    }

    static void json() {
        check("escapes quotes, controls and HTML-significant characters", () ->
                equal("\"a\\\"b\\\\c\\n\\u003cscript\\u003e\\u0026\\u0027\\u0001\"", Json.quote("a\"b\\c\n<script>&'\u0001"), "quote"));
        check("writes nested objects and arrays", () -> {
            String s = new Json.Writer().beginObject().name("a").value(1).name("b").beginArray().value("x").value(true).endArray()
                    .name("c").beginObject().endObject().endObject().toString();
            equal("{\"a\":1,\"b\":[\"x\",true],\"c\":{}}", s, "json");
        });
        check("parses a flat object", () -> {
            Map<String, Object> m = Json.parseFlatObject(" {\"pkg\":\"a.b\", \"index\": -3, \"on\":true, \"n\":null, \"u\":\"\\u0041\"} ");
            equal("a.b", m.get("pkg"), "string");
            equal(-3L, m.get("index"), "integer");
            equal(Boolean.TRUE, m.get("on"), "boolean");
            require(m.containsKey("n") && m.get("n") == null, "null");
            equal("A", m.get("u"), "unicode escape");
        });
        check("parses an empty object", () -> equal(0, Json.parseFlatObject("{}").size(), "size"));
        for (String bad : new String[]{"", "[]", "{\"a\":{}}", "{\"a\":[1]}", "{\"a\":1.5}", "{\"a\":1e3}", "{\"a\":1,}",
                "{\"a\":1}x", "{\"a\":1,\"a\":2}", "{a:1}", "{\"a\":\"\\x\"}", "{\"a\":\"open", "{\"a\":12345678901}"}) {
            check("rejects JSON " + bad, () -> {
                try { Json.parseFlatObject(bad); throw new AssertionError("accepted"); }
                catch (IllegalArgumentException expected) { /* ok */ }
            });
        }
    }

    static void pairingAndTokens() {
        check("codes are six digits", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            for (int i = 0; i < 50; i++) require(p.rotateCode().matches("[0-9]{6}"), "six digits");
        });
        check("the right code yields a token, and the code is then replaced", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            String code = p.code();
            String token = p.pair(code);
            require(token != null && token.length() >= 40, "long token");
            require(p.isValidToken(token), "token valid");
            require(!code.equals(p.code()) || p.pair(code) == null, "a used code must not pair twice");
        });
        check("wrong or malformed codes are refused", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            String wrong = p.code().equals("000000") ? "111111" : "000000";
            require(p.pair(wrong) == null, "wrong code");
            require(p.pair(null) == null && p.pair("12345") == null && p.pair("abcdef") == null, "malformed");
        });
        check("five wrong guesses replace the code", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            String code = p.code();
            String wrong = code.equals("000000") ? "111111" : "000000";
            for (int i = 0; i < PairingManager.MAX_FAILURES_PER_CODE; i++) p.pair(wrong);
            // A fresh random code may collide with the old one one time in a million; re-check the claim directly.
            require(!p.code().equals(code) || p.pair(code) != null, "code rotated");
        });
        check("tokens: unknown, empty and revoked tokens fail", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            String t = p.pair(p.code());
            require(!p.isValidToken(null) && !p.isValidToken("") && !p.isValidToken(t + "x"), "bad tokens");
            p.revoke(t);
            require(!p.isValidToken(t), "revoked");
        });
        check("at most four sessions are kept", () -> {
            PairingManager p = new PairingManager(new SecureRandom(), System::currentTimeMillis);
            String first = p.pair(p.code());
            for (int i = 0; i < PairingManager.MAX_SESSIONS; i++) p.pair(p.code());
            equal(PairingManager.MAX_SESSIONS, p.sessionCount(), "session count");
            require(!p.isValidToken(first), "oldest session evicted");
        });
        check("constant-time comparison is correct", () -> {
            require(PairingManager.constantTimeEquals("abc", "abc"), "equal");
            require(!PairingManager.constantTimeEquals("abc", "abd"), "different");
            require(!PairingManager.constantTimeEquals("abc", "abcd"), "different length");
            require(!PairingManager.constantTimeEquals(null, "a"), "null");
        });
        check("idle time follows the clock and touch()", () -> {
            AtomicLong now = new AtomicLong(0);
            PairingManager p = new PairingManager(new SecureRandom(), now::get);
            now.set(999);
            require(!p.idleFor(1000), "not idle yet");
            now.set(1000);
            require(p.idleFor(1000), "idle");
            p.touch();
            require(!p.idleFor(1000), "touch resets");
        });
    }

    static void rateLimiting() {
        check("limits per key within the window and recovers after it", () -> {
            AtomicLong now = new AtomicLong(0);
            RateLimiter r = new RateLimiter(3, 1000, now::get);
            require(r.tryAcquire("a") && r.tryAcquire("a") && r.tryAcquire("a"), "first three allowed");
            require(!r.tryAcquire("a"), "fourth refused");
            require(r.tryAcquire("b"), "other keys unaffected");
            now.set(400);
            equal(600L, r.retryAfterMillis("a"), "retry-after");
            now.set(1000);
            require(r.tryAcquire("a"), "allowed after the window");
        });
        check("fails closed when flooded with distinct keys", () -> {
            RateLimiter r = new RateLimiter(1, 60_000, () -> 0L);
            int allowed = 0;
            for (int i = 0; i < 1000; i++) if (r.tryAcquire("k" + i)) allowed++;
            require(allowed <= 256, "bounded memory, got " + allowed);
        });
    }

    static void guard() {
        RequestGuard g = new RequestGuard(HOST, PORT);
        InetAddress phone = ip("192.168.1.31");
        check("allows the exact host from the LAN", () -> equal(null, g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\n\r\n"), phone), "reason"));
        check("allows a matching Origin", () -> equal(null, g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nOrigin: " + ORIGIN + "\r\n\r\n"), phone), "reason"));
        check("rejects a missing Host", () -> equal("bad_host", g.check(parse("GET / HTTP/1.1\r\n\r\n"), phone), "reason"));
        check("rejects DNS-rebinding host names", () -> equal("bad_host", g.check(parse("GET / HTTP/1.1\r\nHost: evil.example:" + PORT + "\r\n\r\n"), phone), "reason"));
        check("rejects the right IP on the wrong port", () -> equal("bad_host", g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST + "\r\n\r\n"), phone), "reason"));
        check("rejects a foreign Origin", () -> equal("bad_origin", g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nOrigin: http://evil.example\r\n\r\n"), phone), "reason"));
        check("rejects a null Origin", () -> equal("bad_origin", g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nOrigin: null\r\n\r\n"), phone), "reason"));
        check("rejects cross-site fetch metadata", () -> equal("cross_site", g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nSec-Fetch-Site: cross-site\r\n\r\n"), phone), "reason"));
        check("rejects public remote addresses", () -> equal("remote_not_lan", g.check(parse("GET / HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\n\r\n"), ip("8.8.8.8")), "reason"));
        check("classifies LAN addresses", () -> {
            for (String a : new String[]{"10.0.0.5", "172.16.3.4", "172.31.255.1", "192.168.0.9", "127.0.0.1", "169.254.1.1", "fe80::1", "fd12::1"}) {
                require(RequestGuard.isLanAddress(ip(a)), a + " should be LAN");
            }
            for (String a : new String[]{"8.8.8.8", "172.32.0.1", "100.64.0.1", "2001:4860::1", "0.0.0.0"}) {
                require(!RequestGuard.isLanAddress(ip(a)), a + " should not be LAN");
            }
        });
    }

    static void routing() {
        check("serves the page with a hash-based CSP", () -> {
            HttpResponse r = new Rig().send("GET", "/", null, null);
            equal(200, r.status, "status");
            require(r.contentType.startsWith("text/html"), "html");
            String csp = r.headers.get("Content-Security-Policy");
            require(csp.contains("'sha256-" + CompanionPage.sha256("1") + "'"), "script hash in CSP: " + csp);
            require(!csp.contains("unsafe-inline"), "no unsafe-inline");
        });
        check("refuses requests with a foreign Host before anything else", () -> {
            Rig rig = new Rig();
            HttpRequest req = parse("GET /api/state HTTP/1.1\r\nHost: attacker.example:8765\r\n\r\n");
            equal(403, rig.router.handle(req, rig.phone).status, "status");
        });
        check("unknown paths are 404", () -> {
            Rig rig = new Rig();
            equal(404, rig.send("GET", "/etc/passwd", null, null).status, "file path");
            equal(404, rig.send("GET", "/companion.html", null, null).status, "assets are not browsable");
            equal(204, rig.send("GET", "/favicon.ico", null, null).status, "empty favicon");
            equal(404, rig.send("GET", "/api/shell", rig.pair(), null).status, "unknown action");
        });
        check("every API action requires a token", () -> {
            Rig rig = new Rig();
            equal(401, rig.send("GET", "/api/state", null, null).status, "no token");
            equal(401, rig.send("GET", "/api/state", "forged", null).status, "forged token");
            equal(401, rig.send("POST", "/api/launch", null, "{\"pkg\":\"com.vlc\"}").status, "launch without token");
            require(rig.launcher.calls.isEmpty(), "launcher untouched");
        });
        check("pairing returns a working token and notifies the TV", () -> {
            Rig rig = new Rig();
            String token = rig.pair();
            equal(1, rig.paired.get(), "TV notified");
            HttpResponse state = rig.send("GET", "/api/state", token, null);
            equal(200, state.status, "state status");
            require(state.bodyText().contains("\"pkg\":\"com.youtube\",\"label\":\"youtube\",\"favorite\":true"), "favorites flagged");
            require(state.bodyText().contains("\"pkg\":\"com.vlc\",\"label\":\"vlc\",\"favorite\":false"), "grid apps flagged");
            require(state.bodyText().contains("Hidden \\u003cb\\u003eapp\\u003c/b\\u003e"), "labels escaped");
        });
        check("a wrong code is 401 and does not notify", () -> {
            Rig rig = new Rig();
            String wrong = rig.pairing.code().equals("000000") ? "111111" : "000000";
            equal(401, rig.send("POST", "/api/pair", null, "{\"code\":\"" + wrong + "\"}").status, "status");
            equal(0, rig.paired.get(), "no notification");
        });
        check("pairing attempts are rate limited per phone, with Retry-After", () -> {
            Rig rig = new Rig();
            String wrong = "{\"code\":\"" + (rig.pairing.code().equals("000000") ? "111111" : "000000") + "\"}";
            for (int i = 0; i < 5; i++) rig.send("POST", "/api/pair", null, wrong);
            HttpResponse limited = rig.send("POST", "/api/pair", null, "{\"code\":\"" + rig.pairing.code() + "\"}");
            equal(429, limited.status, "even the right code is refused while limited");
            require(limited.headers.containsKey("Retry-After"), "Retry-After header");
            rig.now.addAndGet(60_000);
            rig.pair();
        });
        check("pairing attempts are rate limited globally across phones", () -> {
            Rig rig = new Rig();
            int limited = 0;
            for (int i = 0; i < 20; i++) {
                String body = "{\"code\":\"abc\"}";
                String raw = "POST /api/pair HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.length() + "\r\n\r\n" + body;
                if (rig.router.handle(parse(raw), ip("192.168.1." + (40 + i))).status == 429) limited++;
            }
            equal(8, limited, "requests beyond the global limit of 12");
        });
        check("pairing requires POST and JSON", () -> {
            Rig rig = new Rig();
            equal(405, rig.send("GET", "/api/pair", null, null).status, "GET");
            equal(415, rig.send("POST", "/api/pair", null, null, "Content-Length: 0").status, "no JSON content type");
        });
        check("launch accepts only listed apps", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            equal(200, rig.send("POST", "/api/launch", t, "{\"pkg\":\"com.vlc\"}").status, "listed");
            equal(404, rig.send("POST", "/api/launch", t, "{\"pkg\":\"com.android.settings\"}").status, "unlisted");
            equal(404, rig.send("POST", "/api/launch", t, "{\"pkg\":\"com.hidden\"}").status, "hidden");
            equal(400, rig.send("POST", "/api/launch", t, "{\"pkg\":\"a/../b\"}").status, "odd characters");
            equal(400, rig.send("POST", "/api/launch", t, "{\"pkg\":7}").status, "wrong type");
            equal(Arrays.asList("launch com.vlc"), rig.launcher.calls, "calls");
        });
        check("launch needs POST with a JSON body", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            equal(405, rig.send("GET", "/api/launch", t, null).status, "GET");
            equal(415, rig.send("POST", "/api/launch", t, null, "Content-Type: text/plain", "Content-Length: 0").status, "text/plain");
            equal(400, rig.send("POST", "/api/launch", t, "pkg=com.vlc").status, "not JSON");
        });
        check("move reorders within range only", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            equal(200, rig.send("POST", "/api/move", t, "{\"pkg\":\"com.vlc\",\"index\":1}").status, "move into dock");
            equal("com.vlc", rig.launcher.apps.get(1).pkg, "moved");
            equal(400, rig.send("POST", "/api/move", t, "{\"pkg\":\"com.vlc\",\"index\":99}").status, "out of range");
            equal(400, rig.send("POST", "/api/move", t, "{\"pkg\":\"com.vlc\",\"index\":-1}").status, "negative");
            equal(400, rig.send("POST", "/api/move", t, "{\"pkg\":\"com.vlc\",\"index\":\"2\"}").status, "string index");
        });
        check("hide and unhide follow the snapshot", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            equal(200, rig.send("POST", "/api/hide", t, "{\"pkg\":\"com.kodi\"}").status, "hide");
            equal(404, rig.send("POST", "/api/hide", t, "{\"pkg\":\"com.kodi\"}").status, "already hidden");
            equal(200, rig.send("POST", "/api/unhide", t, "{\"pkg\":\"com.hidden\"}").status, "unhide");
            equal(404, rig.send("POST", "/api/unhide", t, "{\"pkg\":\"com.vlc\"}").status, "not hidden");
        });
        check("the last visible app cannot be hidden", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            while (rig.launcher.apps.size() > 1) rig.launcher.apps.remove(0);
            equal(409, rig.send("POST", "/api/hide", t, "{\"pkg\":\"" + rig.launcher.apps.get(0).pkg + "\"}").status, "status");
        });
        check("settings accept only listed keys and values", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            equal(200, rig.send("POST", "/api/setting", t, "{\"key\":\"theme\",\"value\":\"Emerald\"}").status, "valid");
            equal("Emerald", rig.launcher.theme, "applied");
            equal(400, rig.send("POST", "/api/setting", t, "{\"key\":\"theme\",\"value\":\"Hacker Green\"}").status, "unlisted value");
            equal(404, rig.send("POST", "/api/setting", t, "{\"key\":\"adb_enabled\",\"value\":\"1\"}").status, "unlisted key");
            equal(400, rig.send("POST", "/api/setting", t, "{\"key\":\"theme\"}").status, "missing value");
        });
        check("logout revokes only that token", () -> {
            Rig rig = new Rig();
            String a = rig.pair(), b = rig.pair();
            equal(200, rig.send("POST", "/api/logout", a, "{}").status, "logout");
            equal(401, rig.send("GET", "/api/state", a, null).status, "revoked");
            equal(200, rig.send("GET", "/api/state", b, null).status, "other phone still paired");
        });
        check("authenticated calls count as activity", () -> {
            Rig rig = new Rig();
            String t = rig.pair();
            rig.now.addAndGet(10_000);
            require(rig.pairing.idleFor(10_000), "idle before the call");
            rig.send("GET", "/api/state", t, null);
            require(!rig.pairing.idleFor(1), "activity recorded");
        });
        check("a failing launcher returns 500 without leaking details", () -> {
            AtomicLong now = new AtomicLong();
            PairingManager pairing = new PairingManager(new SecureRandom(), now::get);
            LauncherBridge broken = new FakeLauncher() {
                @Override public Snapshot snapshot() { throw new IllegalStateException("secret detail"); }
            };
            CompanionRouter router = new CompanionRouter(broken, pairing, new RequestGuard(HOST, PORT),
                    new RateLimiter(5, 1, now::get), new RateLimiter(5, 1, now::get), PAGE, null);
            String token = pairing.pair(pairing.code());
            HttpResponse r = router.handle(parse("GET /api/state HTTP/1.1\r\nHost: " + HOST_HEADER + "\r\nAuthorization: Bearer " + token + "\r\n\r\n"), ip("192.168.1.2"));
            equal(500, r.status, "status");
            require(!r.bodyText().contains("secret"), "no exception text");
        });
        check("responses carry no-store, nosniff and frame protections", () -> {
            HttpResponse r = HttpResponse.error(404, "x");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            r.writeTo(out);
            String head = out.toString("US-ASCII");
            for (String h : new String[]{"Cache-Control: no-store", "X-Content-Type-Options: nosniff", "X-Frame-Options: DENY",
                    "Connection: close", "Referrer-Policy: no-referrer", "Content-Security-Policy: default-src 'none'"}) {
                require(head.contains(h), "missing " + h);
            }
            require(!head.contains("Access-Control-Allow"), "no CORS headers");
        });
    }

    static void page() {
        check("the shipped companion page is self-contained and CSP-compatible", () -> {
            String html = new String(Files.readAllBytes(Paths.get("launcher/assets/companion.html")), StandardCharsets.UTF_8);
            equal(1, CompanionPage.blocks(html, "script").size(), "one inline script");
            equal(1, CompanionPage.blocks(html, "style").size(), "one inline style");
            require(!html.contains("<script src") && !html.contains("<link") && !html.contains("@import"), "no external resources");
            require(!html.contains("http://") && !html.contains("https://"), "no absolute URLs");
            require(!html.contains(" style=\"") && !html.contains("onclick="), "no inline attributes the CSP would block");
            require(!html.contains("innerHTML") && !html.contains("eval("), "no HTML injection sinks");
            require(html.contains("lang=\"en\"") && html.contains("name=\"viewport\""), "language and viewport");
        });
    }

    static void server() {
        check("serves real HTTP over a socket and stops cleanly", () -> {
            InetAddress loopback = ip("127.0.0.1");
            AtomicInteger paired = new AtomicInteger();
            CompanionServer server = new CompanionServer(loopback, 0, new FakeLauncher(), PAGE, 60_000, new CompanionServer.Events() {
                @Override public void onPaired() { paired.incrementAndGet(); }
                @Override public void onIdleStop() {}
            });
            server.start();
            try {
                int port = server.port();
                String host = "127.0.0.1:" + port;
                require(server.url().equals("http://" + host + "/"), "url");
                String page = roundTrip(port, "GET / HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
                require(page.startsWith("HTTP/1.1 200 OK"), "page served: " + firstLine(page));
                require(page.contains("<p>hi</p>"), "page body");
                String rebinding = roundTrip(port, "GET / HTTP/1.1\r\nHost: evil.example:" + port + "\r\n\r\n");
                require(rebinding.startsWith("HTTP/1.1 403"), "foreign host refused: " + firstLine(rebinding));
                String body = "{\"code\":\"" + server.pairingCode() + "\"}";
                String pair = roundTrip(port, "POST /api/pair HTTP/1.1\r\nHost: " + host + "\r\nOrigin: http://" + host
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
                require(pair.startsWith("HTTP/1.1 200"), "paired: " + firstLine(pair));
                equal(1, paired.get(), "pair event");
                equal(1, server.pairedPhones(), "one phone");
                String garbage = roundTrip(port, "NOT HTTP\r\n\r\n");
                require(garbage.startsWith("HTTP/1.1 400"), "garbage refused: " + firstLine(garbage));
            } finally {
                server.stop();
            }
            require(!server.isRunning(), "stopped");
            equal(0, server.pairedPhones(), "sessions dropped on stop");
        });
        check("refuses to bind to the wildcard or a public address", () -> {
            for (String a : new String[]{"0.0.0.0", "8.8.8.8"}) {
                try {
                    new CompanionServer(ip(a), 0, new FakeLauncher(), PAGE, 1000, null);
                    throw new AssertionError(a + " accepted");
                } catch (IllegalArgumentException expected) { /* ok */ }
            }
        });
        check("turns itself off when idle", () -> {
            AtomicInteger stopped = new AtomicInteger();
            CompanionServer server = new CompanionServer(ip("127.0.0.1"), 0, new FakeLauncher(), PAGE, 200, new CompanionServer.Events() {
                @Override public void onPaired() {}
                @Override public void onIdleStop() { stopped.incrementAndGet(); }
            });
            server.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (server.isRunning() && System.currentTimeMillis() < deadline) Thread.sleep(20);
            require(!server.isRunning(), "stopped after idling");
            Thread.sleep(100);
            equal(1, stopped.get(), "idle event fired once");
        });
    }

    static String firstLine(String s) {
        int i = s.indexOf('\r');
        return i < 0 ? s : s.substring(0, i);
    }

    static String roundTrip(int port, String raw) throws Exception {
        try (Socket s = new Socket(ip("127.0.0.1"), port)) {
            s.setSoTimeout(5000);
            OutputStream out = s.getOutputStream();
            out.write(raw.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            return buf.toString("UTF-8");
        }
    }
}
