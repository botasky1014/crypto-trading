package com.cryptotrading.order.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Table {@code submit_outbox}: orders waiting to be submitted to Alpaca (P5-T03; the dispatcher is P5-T04). */
@Mapper
public interface SubmitOutboxMapper {

    @Insert("INSERT INTO submit_outbox (order_id) VALUES (#{orderId})")
    int insert(@Param("orderId") long orderId);
}
