package com.cryptotrading.marketdata.mapper;

import com.cryptotrading.marketdata.model.entity.MarketBar;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Tables {@code bar_1m}, {@code bar_agg} and the continuous aggregate {@code bar_1d} (P3-T07). */
@Mapper
public interface BarMapper {

    /** Inserts a minute bar or replaces the stored one (live and backfilled bars may both arrive). */
    @Insert("""
            INSERT INTO bar_1m (symbol, start_time, open, high, low, close, volume, vwap, trade_count)
            VALUES (#{symbol}, #{startTime}, #{open}, #{high}, #{low}, #{close}, #{volume}, #{vwap}, #{tradeCount})
            ON CONFLICT (symbol, start_time) DO UPDATE SET
                open = EXCLUDED.open, high = EXCLUDED.high, low = EXCLUDED.low, close = EXCLUDED.close,
                volume = EXCLUDED.volume, vwap = EXCLUDED.vwap, trade_count = EXCLUDED.trade_count
            """)
    int upsertMinute(MarketBar bar);

    /** Inserts an aggregated bar or replaces it with the newer state of its window. */
    @Insert("""
            INSERT INTO bar_agg (symbol, timeframe, start_time, open, high, low, close, volume, vwap, trade_count)
            VALUES (#{symbol}, #{timeframe}, #{startTime}, #{open}, #{high}, #{low}, #{close}, #{volume}, #{vwap},
                    #{tradeCount})
            ON CONFLICT (symbol, timeframe, start_time) DO UPDATE SET
                open = EXCLUDED.open, high = EXCLUDED.high, low = EXCLUDED.low, close = EXCLUDED.close,
                volume = EXCLUDED.volume, vwap = EXCLUDED.vwap, trade_count = EXCLUDED.trade_count
            """)
    int upsertAggregated(MarketBar bar);

    /** The latest {@code limit} minute bars in {@code [from, to)}, newest first. */
    @Select("""
            SELECT symbol, '1m' AS timeframe, start_time, open, high, low, close, volume, vwap, trade_count
            FROM bar_1m
            WHERE symbol = #{symbol} AND start_time >= #{from} AND start_time < #{to}
            ORDER BY start_time DESC
            LIMIT #{limit}
            """)
    List<MarketBar> selectMinutes(
            @Param("symbol") String symbol,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("limit") int limit);

    /** The latest {@code limit} 5m / 15m / 1h bars in {@code [from, to)}, newest first. */
    @Select("""
            SELECT symbol, timeframe, start_time, open, high, low, close, volume, vwap, trade_count
            FROM bar_agg
            WHERE symbol = #{symbol} AND timeframe = #{timeframe} AND start_time >= #{from} AND start_time < #{to}
            ORDER BY start_time DESC
            LIMIT #{limit}
            """)
    List<MarketBar> selectAggregated(
            @Param("symbol") String symbol,
            @Param("timeframe") String timeframe,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("limit") int limit);

    /** The latest {@code limit} daily bars in {@code [from, to)}, newest first (today included, real-time). */
    @Select("""
            SELECT symbol, '1d' AS timeframe, start_time, open, high, low, close, volume, vwap, trade_count
            FROM bar_1d
            WHERE symbol = #{symbol} AND start_time >= #{from} AND start_time < #{to}
            ORDER BY start_time DESC
            LIMIT #{limit}
            """)
    List<MarketBar> selectDays(
            @Param("symbol") String symbol,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("limit") int limit);

    /** Close of the last minute bar that started at or before {@code at}. */
    @Select("""
            SELECT close FROM bar_1m
            WHERE symbol = #{symbol} AND start_time <= #{at}
            ORDER BY start_time DESC
            LIMIT 1
            """)
    @Nullable
    BigDecimal selectCloseAtOrBefore(@Param("symbol") String symbol, @Param("at") Instant at);

    /** Open of the first minute bar that started after {@code after}. */
    @Select("""
            SELECT open FROM bar_1m
            WHERE symbol = #{symbol} AND start_time > #{after}
            ORDER BY start_time
            LIMIT 1
            """)
    @Nullable
    BigDecimal selectFirstOpenAfter(@Param("symbol") String symbol, @Param("after") Instant after);
}
