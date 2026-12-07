package com.cryptotrading.marketdata.service;

import com.cryptotrading.marketdata.model.dto.WsTicketResponse;
import java.util.Optional;

/**
 * One-time tickets of the browser WebSocket (design.md 7.3): the JWT is not put in the URL; the browser exchanges it
 * for a short-lived ticket bound to the user and connects with that.
 */
public interface WsTicketService {

    /** A new ticket for {@code userId}, valid for {@code market-data.push.ticket-ttl}. */
    WsTicketResponse issue(String userId);

    /** The user of the ticket, which is deleted at the same time; empty when unknown, expired or already used. */
    Optional<String> redeem(String ticket);
}
