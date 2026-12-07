package com.cryptotrading.alpacamock.config;

import com.cryptotrading.alpacamock.model.dto.ApiError;
import com.cryptotrading.alpacamock.model.dto.FaultSettings;
import com.cryptotrading.alpacamock.service.FaultService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * In front of the Alpaca REST endpoints ({@code /v2}, {@code /v1beta3}; not {@code /admin}, {@code /actuator}
 * or the WebSocket upgrades): checks the API key headers, then applies the delay and 429 faults.
 */
@Component
public class ApiFilter extends OncePerRequestFilter {

    static final String KEY_HEADER = "APCA-API-KEY-ID";
    static final String SECRET_HEADER = "APCA-API-SECRET-KEY";

    private final MockProperties properties;
    private final FaultService faults;

    public ApiFilter(MockProperties properties, FaultService faults) {
        this.properties = properties;
        this.faults = faults;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        boolean api = path.startsWith("/v2/") || path.startsWith("/v1beta3/");
        boolean upgrade = "websocket".equalsIgnoreCase(request.getHeader("Upgrade"));
        return !api || upgrade;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!properties.getAuth().accepts(request.getHeader(KEY_HEADER), request.getHeader(SECRET_HEADER))) {
            write(response, HttpStatus.UNAUTHORIZED, new ApiError(40110000, "request is not authorized"));
            return;
        }
        FaultSettings settings = faults.settings();
        if (settings.delayMs() > 0) {
            // Read the whole request first, as Alpaca has it once the client sent it: a client that gives up
            // during the delay still gets its order placed (the "timed out but accepted" case, design.md 5.3.4).
            // Otherwise a client that waits for "100 Continue" would never send the body.
            request = new BufferedBodyRequest(request);
            try {
                TimeUnit.MILLISECONDS.sleep(settings.delayMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (faults.nextRequestRateLimited()) {
            write(response, HttpStatus.TOO_MANY_REQUESTS, new ApiError(42910000, "rate limit exceeded"));
            return;
        }
        chain.doFilter(request, response);
    }

    /** The request with its body read up front. */
    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BufferedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            this.body = request.getInputStream().readAllBytes();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] buffer, int offset, int length) {
                    return in.read(buffer, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Blocking reads only");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    private static void write(HttpServletResponse response, HttpStatus status, ApiError error) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(MockJson.MAPPER.writeValueAsString(error));
    }
}
