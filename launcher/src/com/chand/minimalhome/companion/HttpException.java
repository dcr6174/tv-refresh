package com.chand.minimalhome.companion;

/** A request that cannot be served; carries the HTTP status and a short machine-readable code. */
final class HttpException extends Exception {
    final int status;
    final String code;

    HttpException(int status, String code) {
        super(status + " " + code);
        this.status = status;
        this.code = code;
    }
}
