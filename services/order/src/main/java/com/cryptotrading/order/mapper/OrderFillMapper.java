package com.cryptotrading.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.order.model.entity.OrderFill;
import java.math.BigDecimal;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Table {@code order_fill} (P5-T06). */
@Mapper
public interface OrderFillMapper extends BaseMapper<OrderFill> {

    /**
     * Stores the execution unless its Alpaca execution id is already stored (a repeated trade update); concurrency
     * safe. The entity gets the audit columns filled.
     *
     * @return 1 when stored, 0 when the execution was known
     */
    @Insert("""
            INSERT INTO order_fill (order_id, execution_id, qty, price, filled_at, created_at, created_by, updated_at,
                updated_by, version)
            VALUES (#{orderId}, #{executionId}, #{qty}, #{price}, #{filledAt}, #{createdAt}, #{createdBy},
                #{updatedAt}, #{updatedBy}, #{version})
            ON CONFLICT (execution_id) DO NOTHING
            """)
    int insertIfAbsent(OrderFill fill);

    /** Sum of the recorded executions' quantities of the order (0 when none). */
    @Select("SELECT coalesce(sum(qty), 0) FROM order_fill WHERE order_id = #{orderId}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    BigDecimal sumQty(@Param("orderId") long orderId);

    /** Sum of quantity x price of the recorded executions of the order (0 when none). */
    @Select("SELECT coalesce(sum(qty * price), 0) FROM order_fill WHERE order_id = #{orderId}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    BigDecimal sumValue(@Param("orderId") long orderId);
}
