package com.cryptotrading.gateway.problem;

import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.server.reactive.ServerHttpRequest;

/**
 * Trace id for Problem Details and error logs: the one in the W3C {@code traceparent} request
 * header, else a new random id (reactive counterpart of common-web's servlet version; tracing is
 * wired in P8).
 */
final class TraceIds {

    static final String TRACEPARENT_HEADER = "traceparent";

    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final String INVALID_TRACE_ID = "0".repeat(32);

    private TraceIds() {}

    static String resolve(ServerHttpRequest request) {
        String header = request.getHeaders().getFirst(TRACEPARENT_HEADER);
        if (header != null) {
            Matcher m = TRACEPARENT.matcher(header.trim());
            if (m.matches() && !m.group(1).equals(INVALID_TRACE_ID)) {
                return m.group(1);
            }
        }
        byte[] bytes = new byte[16];
        ThreadLocalRandom.current().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
