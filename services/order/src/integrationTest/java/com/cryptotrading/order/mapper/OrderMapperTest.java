package com.cryptotrading.order.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.test.autoconfigure.MybatisPlusTest;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.cryptotrading.order.statemachine.TransitionGuard;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The Flyway schema (in schema "order", a reserved word) and the guarded status update on real PostgreSQL: stale,
 * repeated and concurrent updates change nothing.
 */
@MybatisPlusTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@TestPropertySource(locations = "classpath:no-nacos.properties", properties = "spring.flyway.create-schemas=true")
class OrderMapperTest {

    static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Autowired
    OrderMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    SubmitOutboxMapper submitOutbox;

    Order insert(OrderStatus status) {
        Order order = new Order();
        long id = mapper.nextId();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId("user-1");
        order.setSymbol("BTC/USD");
        order.setSource(OrderSource.MANUAL);
        order.setType(OrderType.LIMIT);
        order.setSide(OrderSide.BUY);
        order.setTif(TimeInForce.GTC);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("50000"));
        order.setStatus(status);
        mapper.insert(order);
        return order;
    }

    int move(Order order, long version, OrderStatus from, OrderStatus to, TransitionGuard guard) {
        return move(order, version, from, to, guard, null);
    }

    int move(Order order, long version, OrderStatus from, OrderStatus to, TransitionGuard guard, BigDecimal filled) {
        return mapper.transition(
                Objects.requireNonNull(order.getId()),
                version,
                from,
                to,
                to.rank(),
                guard,
                filled,
                filled == null ? null : new BigDecimal("50000"),
                null,
                null,
                NOW,
                "system:order");
    }

    Map<String, Object> row(Order order) {
        return jdbc.queryForMap(
                "SELECT status, status_rank, version, filled_qty, updated_by FROM orders WHERE id = ?", order.getId());
    }

    @Test
    void theRecoveryJobsReadQuietOrdersInPagesById() {
        Order quiet1 = insert(OrderStatus.ACCEPTED);
        Order recent = insert(OrderStatus.ACCEPTED);
        Order quiet2 = insert(OrderStatus.CANCEL_REQUESTED);
        Order otherStatus = insert(OrderStatus.FILLED);
        Order quiet3 = insert(OrderStatus.PARTIALLY_FILLED);
        for (Order order : List.of(quiet1, quiet2, otherStatus, quiet3)) {
            jdbc.update("UPDATE orders SET updated_at = now() - interval '10 minutes' WHERE id = ?", order.getId());
        }
        List<OrderStatus> open =
                List.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED, OrderStatus.CANCEL_REQUESTED);
        Instant before = Instant.now().minusSeconds(60);
        long start = Objects.requireNonNull(quiet1.getId()) - 1;

        List<Order> first = mapper.selectUnchangedSince(open, before, start, 2);
        List<Order> second =
                mapper.selectUnchangedSince(open, before, first.getLast().getId(), 2);

        assertThat(first).extracting(Order::getId).containsExactly(quiet1.getId(), quiet2.getId());
        assertThat(second).extracting(Order::getId).containsExactly(quiet3.getId());
        assertThat(mapper.countByStatus(OrderStatus.CANCEL_REQUESTED))
                .isEqualTo(jdbc.queryForObject(
                        "SELECT count(*) FROM orders WHERE status = 'CANCEL_REQUESTED'", Long.class));
        assertThat(mapper.countGroupByStatus())
                .filteredOn(row -> "CANCEL_REQUESTED".equals(row.get("status")))
                .singleElement()
                .satisfies(row -> assertThat(((Number) row.get("orders")).longValue())
                        .isEqualTo(mapper.countByStatus(OrderStatus.CANCEL_REQUESTED)));
        assertThat(recent.getId()).isNotNull();
    }

    @Test
    void theMetricLabelsAreEveryDistinctSymbolSideTypeAndSource() {
        insert(OrderStatus.ACCEPTED);
        insert(OrderStatus.FILLED);
        Order sell = insert(OrderStatus.NEW);
        jdbc.update(
                "UPDATE orders SET symbol = 'ETH/USD', side = 'SELL', type = 'MARKET', source = 'STRATEGY',"
                        + " limit_price = NULL WHERE id = ?",
                sell.getId());

        List<String> labels = mapper.selectMetricLabels().stream()
                .map(o -> o.getSymbol() + " " + o.getSide() + " " + o.getType() + " " + o.getSource())
                .toList();

        assertThat(labels).doesNotHaveDuplicates().contains("BTC/USD BUY LIMIT MANUAL", "ETH/USD SELL MARKET STRATEGY");
    }

    @Test
    void theGeneratedRankEqualsTheEnumRankForEveryStatus() {
        for (OrderStatus status : OrderStatus.values()) {
            Order order = insert(status);
            assertThat(((Number) row(order).get("status_rank")).intValue())
                    .as(status.name())
                    .isEqualTo(status.rank());
        }
    }

    @Test
    void aForwardMoveChangesStatusAndVersion() {
        Order order = insert(OrderStatus.SUBMITTING);

        assertThat(move(order, 0, OrderStatus.SUBMITTING, OrderStatus.ACCEPTED, TransitionGuard.FORWARD))
                .isEqualTo(1);

        assertThat(row(order))
                .containsEntry("status", "ACCEPTED")
                .containsEntry("version", 1L)
                .containsEntry("updated_by", "system:order");
    }

    @Test
    void staleRepeatedAndConcurrentUpdatesChangeNothing() {
        Order order = insert(OrderStatus.ACCEPTED);
        assertThat(move(order, 0, OrderStatus.ACCEPTED, OrderStatus.FILLED, TransitionGuard.FORWARD))
                .isEqualTo(1);

        // A late "new" report: FILLED is already further than ACCEPTED.
        assertThat(move(order, 1, OrderStatus.SUBMITTING, OrderStatus.ACCEPTED, TransitionGuard.FORWARD))
                .isZero();
        // The same report again: equal rank is not forward.
        assertThat(move(order, 1, OrderStatus.ACCEPTED, OrderStatus.CANCELED, TransitionGuard.FORWARD))
                .isZero();
        // A writer that read an older version.
        Order other = insert(OrderStatus.ACCEPTED);
        assertThat(move(other, 0, OrderStatus.ACCEPTED, OrderStatus.CANCEL_REQUESTED, TransitionGuard.FORWARD))
                .isEqualTo(1);
        assertThat(move(other, 0, OrderStatus.ACCEPTED, OrderStatus.FILLED, TransitionGuard.FORWARD))
                .isZero();

        assertThat(row(order)).containsEntry("status", "FILLED").containsEntry("version", 1L);
        assertThat(row(other)).containsEntry("status", "CANCEL_REQUESTED");
    }

    @Test
    void resubmitOnlyLeavesUnknown() {
        Order unknown = insert(OrderStatus.UNKNOWN);
        assertThat(move(unknown, 0, OrderStatus.UNKNOWN, OrderStatus.SUBMITTING, TransitionGuard.EXACT_STATUS))
                .isEqualTo(1);
        assertThat(row(unknown)).containsEntry("status", "SUBMITTING");

        // A report moved the order to ACCEPTED before the recovery job got its 404 answer.
        Order accepted = insert(OrderStatus.UNKNOWN);
        assertThat(move(accepted, 0, OrderStatus.UNKNOWN, OrderStatus.ACCEPTED, TransitionGuard.FORWARD))
                .isEqualTo(1);
        assertThat(move(accepted, 1, OrderStatus.UNKNOWN, OrderStatus.SUBMITTING, TransitionGuard.EXACT_STATUS))
                .isZero();
        assertThat(row(accepted)).containsEntry("status", "ACCEPTED");
    }

    @Test
    void partialFillsOnlyAdvanceTheCumulativeQuantity() {
        Order order = insert(OrderStatus.ACCEPTED);
        assertThat(move(
                        order,
                        0,
                        OrderStatus.ACCEPTED,
                        OrderStatus.PARTIALLY_FILLED,
                        TransitionGuard.FORWARD,
                        new BigDecimal("0.0003")))
                .isEqualTo(1);
        assertThat(move(
                        order,
                        1,
                        OrderStatus.PARTIALLY_FILLED,
                        OrderStatus.PARTIALLY_FILLED,
                        TransitionGuard.FILL_PROGRESS,
                        new BigDecimal("0.0006")))
                .isEqualTo(1);

        // Repeated or out-of-order report with a smaller cumulative quantity.
        for (String stale : List.of("0.0006", "0.0003")) {
            assertThat(move(
                            order,
                            2,
                            OrderStatus.PARTIALLY_FILLED,
                            OrderStatus.PARTIALLY_FILLED,
                            TransitionGuard.FILL_PROGRESS,
                            new BigDecimal(stale)))
                    .isZero();
        }

        Map<String, Object> row = row(order);
        assertThat(row).containsEntry("status", "PARTIALLY_FILLED").containsEntry("version", 2L);
        assertThat((BigDecimal) row.get("filled_qty")).isEqualByComparingTo("0.0006");
    }

    @Test
    void theFilledQuantityNeverDecreasesOnAForwardMove() {
        Order order = insert(OrderStatus.ACCEPTED);
        move(
                order,
                0,
                OrderStatus.ACCEPTED,
                OrderStatus.PARTIALLY_FILLED,
                TransitionGuard.FORWARD,
                new BigDecimal("0.0008"));
        move(
                order,
                1,
                OrderStatus.PARTIALLY_FILLED,
                OrderStatus.CANCELED,
                TransitionGuard.FORWARD,
                new BigDecimal("0.0005"));

        assertThat((BigDecimal) row(order).get("filled_qty")).isEqualByComparingTo("0.0008");
    }

    // One violation per case: the first one aborts the test's transaction.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "type = 'STOP'", // only MARKET and LIMIT
                "tif = 'FOK'", // only GTC and IOC
                "notional = 10", // qty and notional together
                "status = 'PENDING'",
                "limit_price = NULL" // a limit order without a price
            })
    void onlyValidOrdersAreStored(String change) {
        Order order = insert(OrderStatus.NEW);

        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET " + change + " WHERE id = ?", order.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theOtherTablesExist() {
        assertThat(jdbc.queryForList(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'order'", String.class))
                .contains(
                        "orders",
                        "order_fill",
                        "order_idempotency",
                        "int_lock",
                        "leader_epoch",
                        "outbox",
                        "audit_outbox",
                        "consumed_event",
                        "shedlock",
                        "flyway_schema_history");
    }

    @Test
    void submitMessagesAreClaimedOncePerLeaseAndPostponedOrDoneOnRequest() {
        // One transaction: now() is the same for every statement, so "due" means next_attempt_at <= that time.
        long first = Objects.requireNonNull(insert(OrderStatus.FUNDS_FROZEN).getId());
        long second = Objects.requireNonNull(insert(OrderStatus.FUNDS_FROZEN).getId());
        long third = Objects.requireNonNull(insert(OrderStatus.FUNDS_FROZEN).getId());
        for (long id : List.of(first, second, third)) {
            submitOutbox.insert(id);
        }

        assertThat(submitOutbox.claimDue(2, 60_000)).containsExactlyInAnyOrder(first, second);
        // Claimed ones belong to the claimer until the lease ends.
        assertThat(submitOutbox.claimDue(10, 60_000)).containsExactly(third);
        assertThat(submitOutbox.claimDue(10, 60_000)).isEmpty();

        // Postponed by 0 ms: due again; done: never again.
        submitOutbox.postpone(first, 0, "no Alpaca token (USER)");
        submitOutbox.markSent(second, null);
        submitOutbox.postpone(second, 0, "too late");
        assertThat(submitOutbox.claimDue(10, 60_000)).containsExactly(first);
        assertThat(jdbc.queryForObject("SELECT last_error FROM submit_outbox WHERE order_id = ?", String.class, first))
                .isEqualTo("no Alpaca token (USER)");
        assertThat(jdbc.queryForObject("SELECT status FROM submit_outbox WHERE order_id = ?", String.class, second))
                .isEqualTo("SENT");

        submitOutbox.countAttempt(first);
        assertThat(jdbc.queryForObject("SELECT attempts FROM submit_outbox WHERE order_id = ?", Integer.class, first))
                .isEqualTo(1);
    }
}
