package com.chand.minimalhome;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import com.chand.minimalhome.companion.CompanionServer;
import com.chand.minimalhome.companion.LauncherBridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Android glue for the opt-in phone companion. Finds the TV's LAN address, serves the bundled
 * companion page, and runs every launcher change on the main thread through MainActivity.
 * Nothing is persisted: the companion is off whenever the launcher process starts.
 */
final class CompanionHost implements LauncherBridge, CompanionServer.Events {
    static final int PORT = 8765;
    static final long IDLE_MILLIS = 15 * 60 * 1000L;
    private static final long UI_TIMEOUT_MS = 3000;

    private final MainActivity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private CompanionServer server;

    CompanionHost(MainActivity activity) {
        this.activity = activity;
    }

    /** Starts serving; returns null on success or a short message for the TV screen. */
    String start() {
        if (isRunning()) return null;
        InetAddress address = lanAddress(activity);
        if (address == null) return "Connect the TV to your home Wi-Fi or Ethernet first";
        byte[] page;
        try {
            page = readAsset("companion.html");
        } catch (IOException e) {
            return "Companion page is missing from this build";
        }
        CompanionServer created = new CompanionServer(address, PORT, this, page, IDLE_MILLIS, this);
        try {
            created.start();
        } catch (IOException e) {
            return "Could not open a network port on the TV";
        }
        server = created;
        android.util.Log.i("MinimalHome", "Phone companion on " + created.url());
        return null;
    }

    void stop() {
        if (server != null) server.stop();
        server = null;
    }

    boolean isRunning() {
        return server != null && server.isRunning();
    }

    String url() { return server == null ? "" : server.url(); }
    String code() { return server == null ? "" : server.pairingCode(); }
    String newCode() { return server == null ? "" : server.newPairingCode(); }
    int pairedPhones() { return server == null ? 0 : server.pairedPhones(); }
    void signOutPhones() { if (server != null) server.signOutPhones(); }

    /** The first private IPv4 address of the active Wi-Fi or Ethernet network, or null. */
    static InetAddress lanAddress(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        Network network = cm.getActiveNetwork();
        if (network == null) return null;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return null;
        LinkProperties link = cm.getLinkProperties(network);
        if (link == null) return null;
        for (LinkAddress la : link.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a;
        }
        return null;
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = activity.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** Runs on the main thread and waits briefly; a stuck UI yields the fallback instead of a hang. */
    private <T> T onMain(Callable<T> task, T fallback) {
        FutureTask<T> future = new FutureTask<>(task);
        if (!main.post(future)) return fallback;
        try {
            T value = future.get(UI_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return value == null ? fallback : value;
        } catch (Exception e) {
            future.cancel(false);
            return fallback;
        }
    }

    // ---------------------------------------------------------------- LauncherBridge (worker threads)

    @Override public Snapshot snapshot() {
        Snapshot s = onMain(activity::companionSnapshot, null);
        if (s == null) throw new IllegalStateException("Launcher did not respond");
        return s;
    }

    @Override public boolean launch(String pkg) {
        return onMain(() -> activity.companionLaunch(pkg), false);
    }

    @Override public boolean move(String pkg, int index) {
        return onMain(() -> activity.companionMove(pkg, index), false);
    }

    @Override public boolean setHidden(String pkg, boolean hidden) {
        return onMain(() -> activity.companionSetHidden(pkg, hidden), false);
    }

    @Override public boolean applySetting(String key, String value) {
        return onMain(() -> activity.companionApplySetting(key, value), false);
    }

    // ---------------------------------------------------------------- events (worker threads)

    @Override public void onPaired() {
        main.post(() -> activity.companionNotice("Phone paired with TV Refresh"));
    }

    @Override public void onIdleStop() {
        main.post(() -> {
            if (server != null && !server.isRunning()) server = null;
            activity.companionNotice("Phone companion turned off after 15 idle minutes");
        });
    }
}
