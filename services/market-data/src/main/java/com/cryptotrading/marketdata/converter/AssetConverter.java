package com.cryptotrading.marketdata.converter;

import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.entity.AssetMeta;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING)
public interface AssetConverter {

    AssetResponse toResponse(AssetMeta asset);
}
