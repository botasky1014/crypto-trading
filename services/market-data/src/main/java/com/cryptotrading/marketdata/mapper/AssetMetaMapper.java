package com.cryptotrading.marketdata.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.marketdata.model.entity.AssetMeta;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AssetMetaMapper extends BaseMapper<AssetMeta> {}
