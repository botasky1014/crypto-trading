package com.cryptotrading.order.client;

import com.cryptotrading.api.ledger.FreezeRequest;
import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.common.web.client.InternalHttpClients;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.dto.FreezeResult;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

/** ledger's internal freeze API (design.md 7.2) with order's service client token (svc-order, internal.ledger). */
@Component
public class LedgerClient {

    private static final Logger log = LoggerFactory.getLogger(LedgerClient.class);

    private final LedgerInternalApi ledger;

    public LedgerClient(InternalHttpClients clients) {
        this.ledger = clients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE);
    }

    /** Never throws: a 4xx is REFUSED with ledger's code (nothing frozen); anything else is UNKNOWN. */
    public FreezeResult freeze(long orderId, String userId, FreezeAmount amount) {
        try {
            ledger.freeze(new FreezeRequest(orderId, userId, amount.asset(), amount.amount()));
            return new FreezeResult(FreezeResult.Outcome.FROZEN, null);
        } catch (HttpClientErrorException e) {
            return new FreezeResult(FreezeResult.Outcome.REFUSED, code(e));
        } catch (RuntimeException e) {
            // RestClientException, but also no ledger instance (load balancer) or no service token (Keycloak).
            log.warn("Freeze of order {} failed: {}", orderId, e.toString());
            return new FreezeResult(FreezeResult.Outcome.UNKNOWN, null);
        }
    }

    /**
     * Releases whatever is frozen for the order; idempotent. Never throws.
     *
     * @return true when nothing is frozen any more (released, or there was no freeze)
     */
    public boolean release(long orderId) {
        try {
            ledger.release(orderId);
            return true;
        } catch (HttpClientErrorException.NotFound e) {
            return true;
        } catch (RuntimeException e) {
            log.warn("Release of the freeze of order {} failed: {}", orderId, e.toString());
            return false;
        }
    }

    private static String code(HttpClientErrorException e) {
        try {
            Map<?, ?> body = e.getResponseBodyAs(Map.class);
            Object code = body == null ? null : body.get("code");
            return code == null ? "HTTP_" + e.getStatusCode().value() : code.toString();
        } catch (RuntimeException parse) {
            return "HTTP_" + e.getStatusCode().value();
        }
    }
}
