package com.cryptotrading.order.job;

import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.service.SubmitService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls {@code submit_outbox} on every instance (no ShedLock: the rows are claimed with {@code SKIP LOCKED}, like the
 * event outbox), so submissions scale with the instances. Polls again at once while a full batch came back.
 */
@Component
class SubmitDispatchJob {

    private final SubmitService submitService;
    private final OrderProperties properties;

    SubmitDispatchJob(SubmitService submitService, OrderProperties properties) {
        this.submitService = submitService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${order.submit.poll-interval:200ms}")
    void dispatch() {
        if (!properties.getSubmit().isEnabled()) {
            return;
        }
        int batch = properties.getSubmit().getBatchSize();
        while (submitService.dispatchDue() >= batch) {
            // A full batch: more may be due.
        }
    }
}
