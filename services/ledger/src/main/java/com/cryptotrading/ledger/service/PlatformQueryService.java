package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.PlatformOverview;

/** The admin's view of the platform's funds ({@code GET /api/admin/platform}). */
public interface PlatformQueryService {

    PlatformOverview overview();
}
