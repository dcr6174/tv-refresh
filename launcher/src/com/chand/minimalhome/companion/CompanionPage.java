package com.chand.minimalhome.companion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Builds a strict Content-Security-Policy that allows only the page's own inline script and style blocks. */
final class CompanionPage {
    private CompanionPage() {}

    static String csp(String html) {
        StringBuilder scripts = new StringBuilder();
        for (String block : blocks(html, "script")) scripts.append(" 'sha256-").append(sha256(block)).append('\'');
        StringBuilder styles = new StringBuilder();
        for (String block : blocks(html, "style")) styles.append(" 'sha256-").append(sha256(block)).append('\'');
        return "default-src 'none';"
                + " script-src" + (scripts.length() == 0 ? " 'none'" : scripts) + ';'
                + " style-src" + (styles.length() == 0 ? " 'none'" : styles) + ';'
                + " connect-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";
    }

    /** Contents of every attribute-free {@code <tag>...</tag>} block, exactly as the browser hashes them. */
    static List<String> blocks(String html, String tag) {
        List<String> out = new ArrayList<>();
        String open = "<" + tag + ">", close = "</" + tag + ">";
        int from = 0;
        while (true) {
            int start = html.indexOf(open, from);
            if (start < 0) break;
            int end = html.indexOf(close, start + open.length());
            if (end < 0) break;
            out.add(html.substring(start + open.length(), end));
            from = end + close.length();
        }
        return out;
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
