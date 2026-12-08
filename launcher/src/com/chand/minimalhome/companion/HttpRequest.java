package com.chand.minimalhome.companion;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A deliberately small HTTP/1.1 request reader. One request per connection, no chunked bodies,
 * strict size limits. Anything unusual is rejected rather than interpreted.
 */
final class HttpRequest {
    static final int MAX_LINE = 2048;
    static final int MAX_HEADER_BYTES = 8192;
    static final int MAX_HEADERS = 32;
    static final int MAX_BODY = 4096;

    final String method;
    final String path;
    final Map<String, String> headers;
    final byte[] body;

    HttpRequest(String method, String path, Map<String, String> headers, byte[] body) {
        this.method = method;
        this.path = path;
        this.headers = Collections.unmodifiableMap(headers);
        this.body = body;
    }

    /** Header value by lower-case name, or null. */
    String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    String bodyText() {
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Reads one request. Throws EOFException if the client closed before sending anything. */
    static HttpRequest read(InputStream in) throws IOException, HttpException {
        String requestLine = readLine(in, MAX_LINE, 414, true);
        String[] parts = requestLine.split(" ", -1);
        if (parts.length != 3) throw new HttpException(400, "bad_request_line");
        String method = parts[0];
        if (method.isEmpty() || method.length() > 10 || !method.matches("[A-Z]+")) throw new HttpException(400, "bad_method");
        if (!parts[2].equals("HTTP/1.1") && !parts[2].equals("HTTP/1.0")) throw new HttpException(505, "http_version");
        String target = parts[1];
        if (!target.startsWith("/")) throw new HttpException(400, "bad_target");
        int query = target.indexOf('?');
        String path = query >= 0 ? target.substring(0, query) : target;
        if (!path.matches("[A-Za-z0-9/._-]*") || path.contains("..")) throw new HttpException(400, "bad_path");

        Map<String, String> headers = new LinkedHashMap<>();
        int headerBytes = 0;
        while (true) {
            String line = readLine(in, MAX_LINE, 431, false);
            if (line.isEmpty()) break;
            headerBytes += line.length() + 2;
            if (headerBytes > MAX_HEADER_BYTES || headers.size() >= MAX_HEADERS) throw new HttpException(431, "headers_too_large");
            int colon = line.indexOf(':');
            if (colon <= 0) throw new HttpException(400, "bad_header");
            String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
            if (!name.matches("[a-z0-9-]+")) throw new HttpException(400, "bad_header_name");
            String value = line.substring(colon + 1).trim();
            if (headers.containsKey(name)) {
                // Duplicate Host/Origin/Content-Length/Authorization headers are a smuggling or confusion risk.
                if (name.equals("host") || name.equals("origin") || name.equals("content-length")
                        || name.equals("authorization") || name.equals("content-type")) {
                    throw new HttpException(400, "duplicate_header");
                }
                value = headers.get(name) + ", " + value;
            }
            headers.put(name, value);
        }
        if (headers.containsKey("transfer-encoding")) throw new HttpException(501, "transfer_encoding");
        int length = 0;
        String declared = headers.get("content-length");
        if (declared != null) {
            if (!declared.matches("[0-9]{1,7}")) throw new HttpException(400, "bad_content_length");
            length = Integer.parseInt(declared);
            if (length > MAX_BODY) throw new HttpException(413, "body_too_large");
        }
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) throw new HttpException(400, "truncated_body");
            read += n;
        }
        return new HttpRequest(method, path, headers, body);
    }

    /** Reads an ASCII line ending in LF (CR optional); rejects control and non-ASCII bytes. */
    private static String readLine(InputStream in, int limit, int tooLongStatus, boolean first) throws IOException, HttpException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (first && line.size() == 0) throw new EOFException();
                throw new HttpException(400, "unexpected_eof");
            }
            if (b == '\n') break;
            if (line.size() >= limit) throw new HttpException(tooLongStatus, "line_too_long");
            line.write(b);
        }
        byte[] bytes = line.toByteArray();
        int end = bytes.length;
        if (end > 0 && bytes[end - 1] == '\r') end--;
        for (int i = 0; i < end; i++) {
            int c = bytes[i] & 0xFF;
            if ((c < 0x20 && c != '\t') || c >= 0x7F) throw new HttpException(400, "bad_characters");
        }
        return new String(bytes, 0, end, StandardCharsets.US_ASCII);
    }
}
