package com.cryptotrading.marketdata.converter;

import com.cryptotrading.marketdata.model.dto.BarResponse;
import com.cryptotrading.marketdata.model.entity.MarketBar;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING)
public interface BarConverter {

    @Mapping(target = "time", source = "startTime")
    BarResponse toResponse(MarketBar bar);
}
