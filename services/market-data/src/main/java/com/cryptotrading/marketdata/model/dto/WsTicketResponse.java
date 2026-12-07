package com.cryptotrading.marketdata.model.dto;

/**
 * A one-time ticket for the browser WebSocket ({@code POST /api/ws-ticket}, design.md 7.3): connect to {@code
 * /ws?ticket=<ticket>} within {@code expiresIn} seconds; the ticket works once.
 *
 * @param ticket opaque, URL-safe
 * @param expiresIn seconds the ticket stays valid
 */
public record WsTicketResponse(String ticket, long expiresIn) {}
