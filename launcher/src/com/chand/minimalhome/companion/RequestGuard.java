package com.chand.minimalhome.companion;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Locale;

/**
 * Rejects requests that are not plainly from the local network to this exact address.
 * Checking Host and Origin defeats DNS rebinding: a hostile web page that tricks the phone's
 * browser into reaching the TV still sends its own host name, which never matches.
 */
final class RequestGuard {
    private final String expectedHost;
    private final String expectedOrigin;

    RequestGuard(String hostAddress, int port) {
        String host = hostAddress.contains(":") ? "[" + hostAddress + "]" : hostAddress;
        expectedHost = (host + ":" + port).toLowerCase(Locale.ROOT);
        expectedOrigin = "http://" + expectedHost;
    }

    String expectedHost() {
        return expectedHost;
    }

    /** Returns null when the request may proceed, otherwise a short reason code. */
    String check(HttpRequest request, InetAddress remote) {
        if (remote == null || !isLanAddress(remote)) return "remote_not_lan";
        String host = request.header("host");
        if (host == null || !host.toLowerCase(Locale.ROOT).equals(expectedHost)) return "bad_host";
        String origin = request.header("origin");
        if (origin != null && !origin.toLowerCase(Locale.ROOT).equals(expectedOrigin)) return "bad_origin";
        String site = request.header("sec-fetch-site");
        if (site != null && !site.equals("same-origin") && !site.equals("none")) return "cross_site";
        return null;
    }

    /** Loopback, private IPv4 (10/8, 172.16/12, 192.168/16), link-local, or IPv6 unique-local. */
    static boolean isLanAddress(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()) return true;
        if (address instanceof Inet6Address) {
            byte first = address.getAddress()[0];
            return (first & 0xFE) == 0xFC; // fc00::/7
        }
        return false;
    }
}
