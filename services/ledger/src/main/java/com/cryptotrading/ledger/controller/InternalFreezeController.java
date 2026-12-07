package com.cryptotrading.ledger.controller;

import com.cryptotrading.ledger.model.dto.FreezeRequest;
import com.cryptotrading.ledger.model.dto.FreezeResponse;
import com.cryptotrading.ledger.service.FreezeService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Freezes for order's saga (design.md 5.3.2, 7.2): service clients with scope {@code internal.ledger} only. */
@RestController
@RequestMapping("/internal/freezes")
public class InternalFreezeController {

    private final FreezeService freezeService;

    public InternalFreezeController(FreezeService freezeService) {
        this.freezeService = freezeService;
    }

    /**
     * Freezes the amount for the order: 201 when created, 200 when the same freeze existed already; 409 with
     * INSUFFICIENT_BALANCE or FREEZE_CONFLICT.
     */
    @PostMapping
    public ResponseEntity<FreezeResponse> freeze(@Valid @RequestBody FreezeRequest request) {
        FreezeResponse freeze = freezeService.freeze(request);
        return ResponseEntity.status(freeze.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(freeze);
    }

    /** Releases what is still frozen for the order (final state, saga compensation). Idempotent: 204; 404 if none. */
    @DeleteMapping("/{orderId}")
    public ResponseEntity<Void> release(@PathVariable long orderId) {
        freezeService.release(orderId);
        return ResponseEntity.noContent().build();
    }
}
