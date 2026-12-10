package com.cryptotrading.account.job;

import com.cryptotrading.account.service.ProfileService;
import com.cryptotrading.common.observability.metrics.AccountMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Refreshes {@code account_users_registered} from the database (design.md 9.1 Overview, P8-T06). Every instance
 * reports it (no lock: one count query a minute); dashboards take {@code max}.
 */
@Component
class UserGaugesJob {

    private static final Logger log = LoggerFactory.getLogger(UserGaugesJob.class);

    private final ProfileService profiles;
    private final AccountMetrics metrics;

    UserGaugesJob(ProfileService profiles, AccountMetrics metrics) {
        this.profiles = profiles;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${account.gauges.refresh-interval:60s}", initialDelayString = "5s")
    void refresh() {
        try {
            metrics.registeredUsers(profiles.registeredUsers());
        } catch (RuntimeException e) {
            log.warn("Refreshing the user gauges failed: {}", e.toString());
        }
    }
}
