package com.cryptotrading.marketdata.job;

import com.cryptotrading.marketdata.service.AssetService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Rewrites Redis {@code md:assets} from the database on every instance (P5-T01): the hash risk reads the asset
 * rules from has no TTL and no lazy fill, so it is refreshed periodically (a few rows; idempotent, no lock). The
 * sync writes it too, right after a change.
 */
@Component
public class AssetPublishJob {

    private static final Logger log = LoggerFactory.getLogger(AssetPublishJob.class);

    private final AssetService assetService;

    public AssetPublishJob(AssetService assetService) {
        this.assetService = assetService;
    }

    @Scheduled(
            fixedDelayString = "${market-data.assets.publish-interval:5m}",
            initialDelayString = "${market-data.assets.publish-initial-delay:10s}")
    public void publish() {
        try {
            assetService.publishAll();
        } catch (RuntimeException e) {
            log.warn("Publishing the asset rules failed: {}", e.toString());
        }
    }
}
