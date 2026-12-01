package com.cryptotrading.alpaca.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Reports a failed {@link AlpacaLiveGuard} check as a readable startup failure. */
class AlpacaLiveGuardFailureAnalyzer extends AbstractFailureAnalyzer<AlpacaLiveEndpointException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, AlpacaLiveEndpointException cause) {
        return new FailureAnalysis(
                cause.getMessage(),
                "Point the alpaca.* endpoints to the paper trading / market data hosts (the defaults) or to"
                        + " alpaca-mock (a host in alpaca.mock-hosts). The system never connects to a live"
                        + " Alpaca account (design.md 8.3). The key comes from Vault secret/crypto-trading/alpaca"
                        + " via spring.config.import=vault://secret/crypto-trading/alpaca (scripts/vault-init.sh).",
                cause);
    }
}
