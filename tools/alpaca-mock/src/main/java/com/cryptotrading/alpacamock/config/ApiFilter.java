package com.cryptotrading.alpacamock.config;

import com.cryptotrading.alpacamock.model.dto.ApiError;
import com.cryptotrading.alpacamock.model.dto.FaultSettings;
import com.cryptotrading.alpacamock.service.FaultService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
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

    private static void write(HttpServletResponse response, HttpStatus status, ApiError error) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(MockJson.MAPPER.writeValueAsString(error));
    }
}
