package com.cryptotrading.architecture.samples.good.client;

import java.math.BigDecimal;
import org.example.web.service.annotation.ThirdPartyExchange;

@ThirdPartyExchange
public interface LedgerClient {
    BigDecimal balance();
}
