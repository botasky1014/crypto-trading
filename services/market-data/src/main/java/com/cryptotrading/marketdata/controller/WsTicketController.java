package com.cryptotrading.marketdata.controller;

import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.marketdata.model.dto.WsTicketResponse;
import com.cryptotrading.marketdata.service.WsTicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tickets of the browser WebSocket (design.md 7.1, 7.3). */
@RestController
@Tag(name = "push", description = "Browser WebSocket")
public class WsTicketController {

    private final WsTicketService tickets;

    public WsTicketController(WsTicketService tickets) {
        this.tickets = tickets;
    }

    @PostMapping("/api/ws-ticket")
    @Operation(summary = "One-time ticket for /ws?ticket=..., valid for 30 seconds")
    public WsTicketResponse issue() {
        return tickets.issue(CurrentUser.get().id());
    }
}
