package com.cryptotrading.gateway.problem;

import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.core.error.ErrorCode;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes an RFC 9457 Problem Details body in the same shape as the services (common-web): {@code
 * title}, {@code status}, {@code detail}, {@code instance}, {@code code}, {@code traceId}.
 */
public class ProblemDetailsWriter {

    public static final String CODE = "code";
    public static final String TRACE_ID = "traceId";

    private final JsonMapper jsonMapper;

    public ProblemDetailsWriter(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /** Generic English detail for a status the gateway itself returns. */
    static String defaultDetail(HttpStatusCode status) {
        return switch (status.value()) {
            case 401 -> "Authentication is required";
            case 403 -> "Access is denied";
            case 404 -> "No route for this path";
            case 429 -> "Too many requests; retry later";
            case 503 -> "Service is unavailable";
            default -> {
                HttpStatus known = HttpStatus.resolve(status.value());
                yield known != null ? known.getReasonPhrase() : "Request failed";
            }
        };
    }

    /** Writes the problem for {@code status} and completes the response; returns the trace id used. */
    public Mono<Void> write(
            ServerHttpRequest request,
            ServerHttpResponse response,
            HttpStatusCode status,
            String detail,
            String traceId) {
        ErrorCode errorCode = CommonErrorCode.fromHttpStatus(status.value());
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(errorCode.title());
        body.setInstance(URI.create(request.getPath().value()));
        body.setProperty(CODE, errorCode.code());
        body.setProperty(TRACE_ID, traceId);
        byte[] bytes = jsonMapper.writeValueAsBytes(body);
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        response.getHeaders().setContentLength(bytes.length);
        return response.writeWith(
                Mono.fromSupplier(() -> response.bufferFactory().wrap(bytes)));
    }

    public Mono<Void> write(ServerHttpRequest request, ServerHttpResponse response, HttpStatusCode status) {
        return write(request, response, status, defaultDetail(status), TraceIds.resolve(request));
    }
}
