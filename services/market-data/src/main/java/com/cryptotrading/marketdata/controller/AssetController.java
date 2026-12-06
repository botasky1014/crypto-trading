package com.cryptotrading.marketdata.controller;

import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.service.AssetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tradable assets (design.md 7.1). */
@RestController
@RequestMapping("/api/assets")
@Tag(name = "assets", description = "Trading pairs and their precision rules")
public class AssetController {

    private final AssetService assetService;

    public AssetController(AssetService assetService) {
        this.assetService = assetService;
    }

    @GetMapping
    @Operation(summary = "The default trading pairs with their precision rules, in display order")
    public List<AssetResponse> list() {
        return assetService.listSubscribed();
    }
}
