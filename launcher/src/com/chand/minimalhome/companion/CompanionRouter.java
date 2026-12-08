package com.chand.minimalhome.companion;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * Maps requests to a fixed whitelist of actions. Nothing here touches files, runs commands or
 * reflects arbitrary input back into the launcher: every package name and setting value must
 * already appear in the launcher's own snapshot.
 */
final class CompanionRouter {
    interface Listener {
        void onPaired();
    }

    private final LauncherBridge bridge;
    private final PairingManager pairing;
    private final RequestGuard guard;
    private final RateLimiter perClient;
    private final RateLimiter global;
    private final byte[] page;
    private final String pageCsp;
    private final Listener listener;

    CompanionRouter(LauncherBridge bridge, PairingManager pairing, RequestGuard guard,
                    RateLimiter perClient, RateLimiter global, byte[] page, Listener listener) {
        this.bridge = bridge;
        this.pairing = pairing;
        this.guard = guard;
        this.perClient = perClient;
        this.global = global;
        this.page = page;
        this.pageCsp = CompanionPage.csp(new String(page, StandardCharsets.UTF_8));
        this.listener = listener;
    }

    HttpResponse handle(HttpRequest req, InetAddress remote) {
        String refused = guard.check(req, remote);
        if (refused != null) return HttpResponse.error(403, refused);
        String path = req.path;
        if (path.equals("/") || path.equals("/index.html")) {
            if (!req.method.equals("GET")) return methodNotAllowed("GET");
            return new HttpResponse(200, "text/html; charset=utf-8", page).header("Content-Security-Policy", pageCsp);
        }
        if (path.equals("/favicon.ico")) return new HttpResponse(204, "image/x-icon", new byte[0]);
        if (!path.startsWith("/api/")) return HttpResponse.error(404, "not_found");
        String action = path.substring(5);
        try {
            if (action.equals("pair")) return pair(req, remote);
            if (!isKnownAction(action)) return HttpResponse.error(404, "not_found");
            String token = bearer(req);
            if (!pairing.isValidToken(token)) return HttpResponse.error(401, "not_paired");
            pairing.touch();
            if (action.equals("state")) {
                if (!req.method.equals("GET")) return methodNotAllowed("GET");
                return HttpResponse.json(200, stateJson(bridge.snapshot()));
            }
            if (!req.method.equals("POST")) return methodNotAllowed("POST");
            Map<String, Object> body = jsonBody(req);
            if (action.equals("logout")) { pairing.revoke(token); return HttpResponse.ok(); }
            LauncherBridge.Snapshot snap = bridge.snapshot();
            switch (action) {
                case "launch": {
                    String pkg = packageArg(body);
                    if (snap.visible(pkg) == null) return HttpResponse.error(404, "unknown_app");
                    return result(bridge.launch(pkg));
                }
                case "move": {
                    String pkg = packageArg(body);
                    if (snap.visible(pkg) == null) return HttpResponse.error(404, "unknown_app");
                    Object index = body.get("index");
                    if (!(index instanceof Long)) return HttpResponse.error(400, "bad_index");
                    long i = (Long) index;
                    if (i < 0 || i >= snap.apps.size()) return HttpResponse.error(400, "bad_index");
                    return result(bridge.move(pkg, (int) i));
                }
                case "hide": {
                    String pkg = packageArg(body);
                    if (snap.visible(pkg) == null) return HttpResponse.error(404, "unknown_app");
                    if (snap.apps.size() <= 1) return HttpResponse.error(409, "keep_one_app");
                    return result(bridge.setHidden(pkg, true));
                }
                case "unhide": {
                    String pkg = packageArg(body);
                    if (snap.hiddenApp(pkg) == null) return HttpResponse.error(404, "unknown_app");
                    return result(bridge.setHidden(pkg, false));
                }
                case "setting": {
                    Object key = body.get("key"), value = body.get("value");
                    if (!(key instanceof String) || !(value instanceof String)) return HttpResponse.error(400, "bad_setting");
                    LauncherBridge.Setting setting = snap.setting((String) key);
                    if (setting == null) return HttpResponse.error(404, "unknown_setting");
                    if (!setting.options.contains(value)) return HttpResponse.error(400, "bad_value");
                    return result(bridge.applySetting(setting.key, (String) value));
                }
                default:
                    return HttpResponse.error(404, "not_found");
            }
        } catch (HttpException e) {
            return HttpResponse.error(e.status, e.code);
        } catch (RuntimeException e) {
            return HttpResponse.error(500, "internal");
        }
    }

    private static boolean isKnownAction(String action) {
        switch (action) {
            case "state": case "launch": case "move": case "hide": case "unhide": case "setting": case "logout":
                return true;
            default:
                return false;
        }
    }

    private HttpResponse pair(HttpRequest req, InetAddress remote) throws HttpException {
        if (!req.method.equals("POST")) return methodNotAllowed("POST");
        String client = remote.getHostAddress();
        // Count every attempt, right or wrong, before looking at the code.
        if (!perClient.tryAcquire(client)) return tooMany(perClient.retryAfterMillis(client));
        if (!global.tryAcquire("all")) return tooMany(global.retryAfterMillis("all"));
        Map<String, Object> body = jsonBody(req);
        Object code = body.get("code");
        String token = pairing.pair(code instanceof String ? (String) code : null);
        if (token == null) return HttpResponse.error(401, "wrong_code");
        if (listener != null) listener.onPaired();
        return HttpResponse.json(200, new Json.Writer().beginObject().name("ok").value(true).name("token").value(token).endObject().toString());
    }

    private static HttpResponse tooMany(long retryMillis) {
        long seconds = Math.max(1, (retryMillis + 999) / 1000);
        return HttpResponse.error(429, "too_many_attempts").header("Retry-After", String.valueOf(seconds));
    }

    private static HttpResponse methodNotAllowed(String allow) {
        return HttpResponse.error(405, "method_not_allowed").header("Allow", allow);
    }

    private static HttpResponse result(boolean ok) {
        return ok ? HttpResponse.ok() : HttpResponse.error(409, "rejected");
    }

    private static String bearer(HttpRequest req) {
        String auth = req.header("authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) return null;
        return auth.substring(7).trim();
    }

    private static Map<String, Object> jsonBody(HttpRequest req) throws HttpException {
        String type = req.header("content-type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) throw new HttpException(415, "json_required");
        try {
            return Json.parseFlatObject(req.bodyText());
        } catch (IllegalArgumentException e) {
            throw new HttpException(400, "bad_json");
        }
    }

    private static String packageArg(Map<String, Object> body) throws HttpException {
        Object pkg = body.get("pkg");
        if (!(pkg instanceof String) || ((String) pkg).length() > 200 || !((String) pkg).matches("[A-Za-z0-9_.]+")) {
            throw new HttpException(400, "bad_package");
        }
        return (String) pkg;
    }

    static String stateJson(LauncherBridge.Snapshot snap) {
        Json.Writer w = new Json.Writer().beginObject();
        w.name("ok").value(true);
        w.name("dockSize").value(LauncherBridge.Snapshot.DOCK_SIZE);
        w.name("apps").beginArray();
        for (int i = 0; i < snap.apps.size(); i++) {
            LauncherBridge.AppEntry a = snap.apps.get(i);
            w.beginObject().name("pkg").value(a.pkg).name("label").value(a.label)
                    .name("favorite").value(i < LauncherBridge.Snapshot.DOCK_SIZE).endObject();
        }
        w.endArray();
        w.name("hidden").beginArray();
        for (LauncherBridge.AppEntry a : snap.hidden) w.beginObject().name("pkg").value(a.pkg).name("label").value(a.label).endObject();
        w.endArray();
        w.name("settings").beginArray();
        for (LauncherBridge.Setting s : snap.settings) {
            w.beginObject().name("key").value(s.key).name("label").value(s.label).name("value").value(s.value);
            w.name("options").beginArray();
            for (String o : s.options) w.value(o);
            w.endArray().endObject();
        }
        w.endArray();
        return w.endObject().toString();
    }
}
