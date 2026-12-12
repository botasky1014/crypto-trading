package com.cryptotrading.perf;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.details;
import static io.gatling.javaapi.core.CoreDsl.doIfOrElse;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.foreach;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.nothingFor;
import static io.gatling.javaapi.core.CoreDsl.pace;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Key scenarios 10 and 12 (design.md 10.4, 13; P9-T09).
 *
 * <ul>
 *   <li>Traders (one user each) query their account, balances, portfolio, orders, strategies and a market snapshot
 *       every {@code PERF_PACE_MS}, place a small market order every {@code PERF_ORDER_EVERY} rounds (sells and buys in turn, a sell first, so
 *       that risk R07, one asset at most 80% of the assets, keeps allowing the buys) and keep {@code
 *       PERF_STRATEGIES_PER_TRADER} MA_CROSS instances running: request rates, Kafka lag (fills) and running strategies
 *       drive the ScaledObjects of every service. Their strategies are paused and deleted at the end.
 *   <li>perf-greedy places orders faster than risk R05 allows (30 a minute): only that user is rejected, the traders'
 *       orders must keep succeeding (assertion below).
 * </ul>
 *
 * Orders lost or not: checked after the run against the order database and ledger's reconciliation
 * (docs/verification/perf/README.md).
 */
public class ScalingSimulation extends Simulation {

    private static final String MA_CROSS = """
            {"type":"MA_CROSS","symbol":"BTC/USD",
             "params":{"timeframe":"5m","fastPeriod":5,"slowPeriod":20,"amount":"11"}}""";

    /** Leftovers of an earlier, interrupted run: the start would fail on the per-user limit. */
    private static final ChainBuilder REMOVE_OLD_STRATEGIES = exec(Requests.get("list strategies", "/api/strategies")
                    .check(jsonPath("$[*].id").findAll().optional().saveAs("oldStrategies")))
            .doIf(session -> session.contains("oldStrategies"))
            .then(foreach("#{oldStrategies}", "sid")
                    .on(exec(Requests.post("pause strategy", "/api/strategies/#{sid}/pause")
                                    .check(status().in(200, 409)))
                            .exec(Requests.delete("delete strategy", "/api/strategies/#{sid}")
                                    .check(status().in(200, 204, 404)))));

    private static final ChainBuilder START_STRATEGIES = exec(session -> session.set("strategies", new ArrayList<>()))
            .repeat(PerfConfig.STRATEGIES_PER_TRADER)
            .on(exec(Requests.post("create strategy", "/api/strategies")
                            .body(StringBody(MA_CROSS))
                            .check(jsonPath("$.id").saveAs("sid")))
                    .exec(Requests.post("start strategy", "/api/strategies/#{sid}/start"))
                    .exec(session -> {
                        List<Object> ids = new ArrayList<>(session.getList("strategies"));
                        ids.add(session.get("sid"));
                        return session.set("strategies", ids);
                    }));

    private static final ChainBuilder STOP_STRATEGIES = foreach("#{strategies}", "sid")
            .on(exec(Requests.post("pause strategy", "/api/strategies/#{sid}/pause"))
                    .exec(Requests.delete("delete strategy", "/api/strategies/#{sid}")
                            .check(status().in(200, 204))));

    /** One round: a query to every service the traders use. */
    private static final ChainBuilder ROUND = exec(Requests.FRESH_TOKEN)
            .exec(Requests.get("me", "/api/me"))
            .exec(Requests.get("balances", "/api/balances"))
            .exec(Requests.get("portfolio", "/api/portfolio"))
            .exec(Requests.get("orders", "/api/orders?page=1&size=20"))
            .exec(Requests.get("strategies", "/api/strategies"))
            .exec(Requests.get("snapshot", "/api/market/BTC-USD/snapshot"));

    private final ScenarioBuilder traders;

    private final ScenarioBuilder greedy;

    private static ScenarioBuilder traders(List<Map<String, Object>> users) {
        return scenario("traders")
                .feed(users.iterator())
                // The first GET /api/me opens the account (1000 USD from PLATFORM).
                .exec(Requests.get("me", "/api/me")
                        .check(jsonPath("$.fundingStatus").is("FUNDED")))
                .exec(REMOVE_OLD_STRATEGIES)
                .exec(START_STRATEGIES)
                .exec(session -> session.set("round", 0))
                .during(PerfConfig.DURATION)
                .on(exec(session -> session.set("round", session.getInt("round") + 1))
                        .pace(PerfConfig.PACE)
                        .exec(ROUND)
                        .doIf(session -> session.getInt("round") % PerfConfig.ORDER_EVERY == 0)
                        .then(doIfOrElse(session -> session.getInt("round") / PerfConfig.ORDER_EVERY % 2 == 0)
                                .then(exec(Requests.marketBuy("place order")
                                        .check(
                                                status().is(202),
                                                jsonPath("$.status").not("REJECTED_LOCAL"))))
                                .orElse(exec(Requests.marketSell("place order")
                                        .check(
                                                status().is(202),
                                                jsonPath("$.status").not("REJECTED_LOCAL"))))))
                .exec(Requests.FRESH_TOKEN)
                .exec(STOP_STRATEGIES);
    }

    private static ScenarioBuilder greedy(List<Map<String, Object>> user) {
        return scenario("greedy user")
                .feed(user.iterator())
                .exec(Requests.get("greedy me", "/api/me"))
                .during(PerfConfig.DURATION)
                .on(pace(Duration.ofMillis(Math.round(1000 / Math.max(PerfConfig.GREEDY_ORDERS_PER_SECOND, 0.001))))
                        .exec(Requests.FRESH_TOKEN)
                        // Accepted (202) whatever risk decides; the rejections (RATE_LIMITED) are counted afterwards.
                        .exec(Requests.marketBuy("greedy order").check(status().in(202, 429))));
    }

    {
        List<String> users = new ArrayList<>(IntStream.rangeClosed(1, PerfConfig.TRADERS)
                .mapToObj(PerfConfig::trader)
                .toList());
        users.add(PerfConfig.GREEDY_USER);
        PerfUsers.ensure(users);
        List<Map<String, Object>> signedIn = Requests.signedIn(users);
        traders = traders(signedIn.subList(0, PerfConfig.TRADERS));
        greedy = greedy(signedIn.subList(PerfConfig.TRADERS, signedIn.size()));

        var tradersInjection = traders.injectOpen(rampUsers(PerfConfig.TRADERS).during(PerfConfig.RAMP));
        setUp(
                        PerfConfig.GREEDY_ORDERS_PER_SECOND > 0
                                ? List.of(
                                        tradersInjection,
                                        greedy.injectOpen(nothingFor(PerfConfig.RAMP), atOnceUsers(1)))
                                : List.of(tradersInjection))
                .protocols(Requests.PROTOCOL)
                .assertions(
                        // Key scenario 12: the others' orders are not affected by perf-greedy's quota.
                        details("place order").successfulRequests().percent().gte(99.0),
                        global().failedRequests().percent().lte(1.0));
    }
}
