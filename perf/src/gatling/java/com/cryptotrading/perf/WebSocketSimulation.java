package com.cryptotrading.perf;

import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.ws;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Browser WebSocket connections to market-data (design.md 7.3, 10.4: it scales on 2000 connections per replica; P9-T09).
 * Each virtual user takes a one-time ticket, connects, subscribes to the BTC/USD ticker and stays connected for {@code
 * PERF_WS_HOLD_SECONDS}, pinging like the frontend. The connections are spread over the traders' accounts: tokens are
 * taken once before the start (the ramp is shorter than their 5 minutes).
 */
public class WebSocketSimulation extends Simulation {

    private static final Duration PING_EVERY = Duration.ofSeconds(15);

    private final ScenarioBuilder browsers;

    {
        List<String> users = IntStream.rangeClosed(1, PerfConfig.TRADERS)
                .mapToObj(PerfConfig::trader)
                .toList();
        PerfUsers.ensure(users);
        List<Map<String, Object>> tokens = Requests.signedIn(users);

        browsers = scenario("browsers")
                .feed(io.gatling.javaapi.core.CoreDsl.listFeeder(tokens).circular())
                .exec(Requests.post("ws ticket", "/api/ws-ticket")
                        .check(jsonPath("$.ticket").saveAs("ticket")))
                .exec(ws("connect").connect("/ws?ticket=#{ticket}"))
                .exec(ws("subscribe").sendText("{\"op\":\"subscribe\",\"channels\":[\"ticker:BTC/USD\"]}"))
                .during(PerfConfig.WS_HOLD)
                .on(exec(ws("ping").sendText("{\"op\":\"ping\"}")).pause(PING_EVERY))
                .exec(ws("close").close());

        setUp(browsers.injectOpen(rampUsers(PerfConfig.WS_CONNECTIONS).during(PerfConfig.WS_RAMP)))
                .protocols(Requests.PROTOCOL)
                .assertions(global().failedRequests().percent().lte(1.0));
    }
}
