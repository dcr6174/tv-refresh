package com.chand.minimalhome.companion;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * A tiny LAN-only HTTP server for the phone companion. It binds to one given address (the TV's
 * Wi-Fi or Ethernet IP, never 0.0.0.0), handles one request per connection on a small worker
 * pool, and stops itself after a period without authenticated activity.
 */
public final class CompanionServer {
    public interface Events {
        void onPaired();
        void onIdleStop();
    }

    static final int READ_TIMEOUT_MS = 5000;
    static final int WORKERS = 3;
    static final int MAX_CONNECTIONS = 8;
    static final int PORT_ATTEMPTS = 5;

    private final InetAddress bindAddress;
    private final int preferredPort;
    private final LauncherBridge bridge;
    private final byte[] page;
    private final long idleMillis;
    private final Events events;
    private final PairingManager pairing;

    private ServerSocket socket;
    private ExecutorService workers;
    private ScheduledExecutorService watchdog;
    private CompanionRouter router;
    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
    private volatile boolean running;

    public CompanionServer(InetAddress bindAddress, int preferredPort, LauncherBridge bridge, byte[] page,
                           long idleMillis, Events events) {
        if (bindAddress == null || bindAddress.isAnyLocalAddress()) throw new IllegalArgumentException("A specific LAN address is required");
        if (!RequestGuard.isLanAddress(bindAddress)) throw new IllegalArgumentException("Not a local-network address");
        this.bindAddress = bindAddress;
        this.preferredPort = preferredPort;
        this.bridge = bridge;
        this.page = page;
        this.idleMillis = idleMillis;
        this.events = events;
        this.pairing = new PairingManager(new SecureRandom(), System::currentTimeMillis);
    }

    /** Binds to the preferred port, or one of the next few if it is taken, and starts serving. */
    public synchronized void start() throws IOException {
        if (running) return;
        IOException last = null;
        for (int i = 0; i < PORT_ATTEMPTS && socket == null; i++) {
            try {
                socket = new ServerSocket(preferredPort == 0 ? 0 : preferredPort + i, 16, bindAddress);
            } catch (IOException e) {
                last = e;
            }
        }
        if (socket == null) throw last != null ? last : new IOException("Could not bind");
        RequestGuard guard = new RequestGuard(bindAddress.getHostAddress(), socket.getLocalPort());
        RateLimiter perClient = new RateLimiter(5, 60_000, System::currentTimeMillis);
        RateLimiter global = new RateLimiter(12, 60_000, System::currentTimeMillis);
        router = new CompanionRouter(bridge, pairing, guard, perClient, global, page, () -> {
            if (events != null) events.onPaired();
        });
        pairing.touch();
        running = true;
        workers = Executors.newFixedThreadPool(WORKERS, r -> daemon(r, "companion-worker"));
        watchdog = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "companion-idle"));
        long check = Math.max(50, Math.min(15_000, idleMillis / 4));
        watchdog.scheduleWithFixedDelay(() -> {
            if (running && pairing.idleFor(idleMillis)) {
                stop();
                if (events != null) events.onIdleStop();
            }
        }, check, check, TimeUnit.MILLISECONDS);
        Thread accept = daemon(this::acceptLoop, "companion-accept");
        accept.start();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private void acceptLoop() {
        ServerSocket server = socket;
        while (running && server != null && !server.isClosed()) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                break;
            }
            if (!slots.tryAcquire()) {
                closeQuietly(client);
                continue;
            }
            try {
                workers.execute(() -> {
                    try { serve(client); } finally { slots.release(); }
                });
            } catch (RejectedExecutionException e) {
                slots.release();
                closeQuietly(client);
            }
        }
    }

    private void serve(Socket client) {
        try {
            client.setSoTimeout(READ_TIMEOUT_MS);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            HttpResponse response;
            try {
                HttpRequest request = HttpRequest.read(in);
                response = router.handle(request, client.getInetAddress());
            } catch (HttpException e) {
                response = HttpResponse.error(e.status, e.code);
            } catch (SocketTimeoutException e) {
                response = HttpResponse.error(408, "timeout");
            }
            response.writeTo(out);
        } catch (EOFException ignored) {
            // Client connected and left without a request.
        } catch (IOException | RuntimeException ignored) {
            // A broken connection must never take the launcher down.
        } finally {
            closeQuietly(client);
        }
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (IOException ignored) {}
    }

    /** Stops listening, drops every session and forgets the pairing code. Safe to call twice. */
    public synchronized void stop() {
        running = false;
        pairing.revokeAll();
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) {}
            socket = null;
        }
        if (workers != null) workers.shutdownNow();
        if (watchdog != null) watchdog.shutdownNow();
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized int port() {
        return socket == null ? -1 : socket.getLocalPort();
    }

    /** The address a phone should open, for example {@code http://192.168.1.20:8765/}. */
    public synchronized String url() {
        String host = bindAddress.getHostAddress();
        if (host.contains(":")) host = "[" + host + "]";
        return "http://" + host + ":" + port() + "/";
    }

    public String pairingCode() {
        return pairing.code();
    }

    public String newPairingCode() {
        return pairing.rotateCode();
    }

    public void signOutPhones() {
        pairing.revokeAll();
    }

    public int pairedPhones() {
        return pairing.sessionCount();
    }
}
