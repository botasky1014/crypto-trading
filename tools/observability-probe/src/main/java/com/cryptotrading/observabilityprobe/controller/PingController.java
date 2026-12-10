package com.cryptotrading.observabilityprobe.controller;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One request = one server span and one log line with its trace ID, both produced by common-observability alone.
 * {@code delayMs} above one second makes the trace slow, so the Collector's tail sampling always keeps it (fast
 * traces are kept at 10%), which makes scripts/check-observability.sh deterministic.
 */
@RestController
public class PingController {

    private static final Logger log = LoggerFactory.getLogger(PingController.class);
    private static final long MAX_DELAY_MS = 5_000;

    @GetMapping("/ping")
    public String ping(@RequestParam(defaultValue = "0") long delayMs) throws InterruptedException {
        long delay = Math.clamp(delayMs, 0, MAX_DELAY_MS);
        if (delay > 0) {
            Thread.sleep(Duration.ofMillis(delay));
        }
        log.info("Ping handled after {} ms", delay);
        return "pong";
    }
}
