package com.cryptotrading.risk.client;

import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import org.springframework.stereotype.Component;

/**
 * ledger's portfolio summary (design.md 7.2, P7-T02) with risk's service client token (svc-risk, internal.ledger):
 * the fallback of R06 / R07 when Redis {@code pf:summary:{userId}} is missing. ledger refills the cache as it answers.
 */
@Component
public class LedgerPortfolioClient {

    private final LedgerInternalApi ledger;

    public LedgerPortfolioClient(InternalHttpClients clients) {
        this.ledger = clients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE);
    }

    /** Throws whatever the call throws (RestClientException, no ledger instance, no token). */
    public PortfolioSummaryResponse summary(String userId) {
        return ledger.portfolioSummary(userId);
    }
}
