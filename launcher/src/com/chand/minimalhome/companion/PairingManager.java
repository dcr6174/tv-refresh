package com.chand.minimalhome.companion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * Pairing code and session tokens. Everything lives in memory only: stopping the companion,
 * or the launcher process ending, signs out every phone.
 */
final class PairingManager {
    static final int MAX_FAILURES_PER_CODE = 5;
    static final int MAX_SESSIONS = 4;

    private final SecureRandom random;
    private final LongSupplier clock;
    private final List<String> tokens = new ArrayList<>();
    private String code;
    private int failures;
    private long lastActivity;

    PairingManager(SecureRandom random, LongSupplier clock) {
        this.random = random;
        this.clock = clock;
        this.lastActivity = clock.getAsLong();
        rotateCode();
    }

    synchronized String code() {
        return code;
    }

    /** Issues a fresh six-digit code; the old one stops working. Existing sessions are kept. */
    synchronized String rotateCode() {
        code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        failures = 0;
        return code;
    }

    /**
     * Returns a new session token when {@code attempt} matches the current code, otherwise null.
     * A used code is replaced at once; too many wrong guesses also replace it.
     */
    synchronized String pair(String attempt) {
        if (attempt == null || !attempt.matches("[0-9]{6}")) {
            registerFailure();
            return null;
        }
        if (!constantTimeEquals(attempt, code)) {
            registerFailure();
            return null;
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        tokens.add(token);
        while (tokens.size() > MAX_SESSIONS) tokens.remove(0);
        rotateCode();
        touch();
        return token;
    }

    private void registerFailure() {
        failures++;
        if (failures >= MAX_FAILURES_PER_CODE) rotateCode();
    }

    /** Checks a token against every session without stopping early. */
    synchronized boolean isValidToken(String token) {
        if (token == null || token.isEmpty()) return false;
        boolean match = false;
        for (String t : tokens) match |= constantTimeEquals(token, t);
        return match;
    }

    synchronized void revoke(String token) {
        for (int i = tokens.size() - 1; i >= 0; i--) if (constantTimeEquals(token, tokens.get(i))) tokens.remove(i);
    }

    synchronized void revokeAll() {
        tokens.clear();
    }

    synchronized int sessionCount() {
        return tokens.size();
    }

    synchronized void touch() {
        lastActivity = clock.getAsLong();
    }

    synchronized boolean idleFor(long millis) {
        return clock.getAsLong() - lastActivity >= millis;
    }

    /** Compares SHA-256 digests so the time taken depends on neither content nor length. */
    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] da = sha.digest(a.getBytes(StandardCharsets.UTF_8));
            byte[] db = sha.digest(b.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(da, db);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
