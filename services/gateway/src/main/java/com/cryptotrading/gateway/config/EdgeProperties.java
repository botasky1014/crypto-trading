package com.cryptotrading.gateway.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code gateway.*} from Nacos {@code gateway.yaml}. Mutable on purpose: Spring Cloud rebinds the
 * bean in place when Nacos pushes a change, and every request reads the current values.
 */
@ConfigurationProperties(prefix = "gateway")
public class EdgeProperties {

    private final RateLimit rateLimit = new RateLimit();
    private final Cors cors = new Cors();

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public Cors getCors() {
        return cors;
    }

    /** Token bucket per user (design.md 6.3 {@code gw:rl:{userId}}). */
    public static class RateLimit {

        /** Tokens added per second, i.e. the sustained request rate. */
        private int replenishRate = 20;

        /** Bucket size, i.e. the largest burst. */
        private long burstCapacity = 40;

        public int getReplenishRate() {
            return replenishRate;
        }

        public void setReplenishRate(int replenishRate) {
            this.replenishRate = replenishRate;
        }

        public long getBurstCapacity() {
            return burstCapacity;
        }

        public void setBurstCapacity(long burstCapacity) {
            this.burstCapacity = burstCapacity;
        }
    }

    /** Browser origins allowed to call the API (the Vite dev server locally). */
    public static class Cors {

        private List<String> allowedOrigins = new ArrayList<>();

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }
}
