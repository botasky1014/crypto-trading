package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AccountBalanceMapper extends BaseMapper<AccountBalance> {}
