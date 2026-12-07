package com.cryptotrading.marketdata.push;

import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.service.WsTicketService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import org.springframework.web.reactive.socket.server.WebSocketService;
import org.springframework.web.reactive.socket.server.support.HandshakeWebSocketService;
import org.springframework.web.reactive.socket.server.upgrade.StandardWebSocketUpgradeStrategy;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebHandler;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /ws?ticket=...} (design.md 7.3). The handshake redeems the one-time ticket ({@code 401} when it is unknown,
 * expired or used); the connection then belongs to the ticket's user and receives the user's private channels.
 * Client messages: {@code subscribe} / {@code unsubscribe} with {@code channels}, and {@code ping}.
 */
@Component
public class PushWebSocketHandler implements WebHandler {

    private static final Logger log = LoggerFactory.getLogger(PushWebSocketHandler.class);

    private final WebSocketService webSocketService =
            new HandshakeWebSocketService(new StandardWebSocketUpgradeStrategy());

    private final WsTicketService tickets;
    private final PushHub hub;
    private final PushFrames frames;
    private final PushMetrics metrics;
    private final MarketDataProperties properties;
    private final JsonMapper json;
    private final PushSession.Settings settings;
    private final Scheduler ticks = Schedulers.parallel();

    public PushWebSocketHandler(
            WsTicketService tickets,
            PushHub hub,
            PushFrames frames,
            PushMetrics metrics,
            MarketDataProperties properties,
            JsonMapper json) {
        this.tickets = tickets;
        this.hub = hub;
        this.frames = frames;
        this.metrics = metrics;
        this.properties = properties;
        this.json = json;
        MarketDataProperties.Push push = properties.getPush();
        this.settings = new PushSession.Settings(
                push.getTickerInterval(), push.getBookInterval(), push.getMaxChannels(), push.getMaxQueuedMessages());
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (!path.isEmpty() && !path.equals("/")) {
            return reject(exchange, HttpStatus.NOT_FOUND);
        }
        // Only a WebSocket handshake may use up a ticket.
        if (!"websocket".equalsIgnoreCase(exchange.getRequest().getHeaders().getUpgrade())) {
            return reject(exchange, HttpStatus.BAD_REQUEST);
        }
        String ticket = exchange.getRequest().getQueryParams().getFirst("ticket");
        if (ticket == null) {
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        }
        return Mono.fromCallable(() -> tickets.redeem(ticket))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(user -> user.isPresent()
                        ? webSocketService.handleRequest(exchange, session -> connect(session, user.get()))
                        : reject(exchange, HttpStatus.UNAUTHORIZED));
    }

    private static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
        return exchange.getResponse().setComplete();
    }

    private Mono<Void> connect(WebSocketSession webSocket, String userId) {
        PushSession session = new PushSession(
                webSocket.getId(),
                userId,
                settings,
                status -> webSocket.close(status).subscribe());
        hub.register(session);
        log.debug("Push connection {} opened", session.id());
        Mono<Void> input = webSocket
                .receive()
                .map(WebSocketMessage::getPayloadAsText)
                .doOnNext(text -> onClientMessage(session, text))
                .then();
        Mono<Void> output = webSocket.send(
                session.output(ticks).doOnNext(metrics::sent).map(frame -> webSocket.textMessage(frame.json())));
        // Ends when the client goes away (input completes) or writing fails; the other side is cancelled.
        return Mono.firstWithSignal(input, output).doFinally(signal -> {
            hub.unregister(session);
            log.debug("Push connection {} closed ({})", session.id(), signal);
        });
    }

    void onClientMessage(PushSession session, String text) {
        JsonNode message;
        try {
            message = json.readTree(text);
        } catch (JacksonException e) {
            session.offer(frames.error("INVALID_MESSAGE", List.of()));
            return;
        }
        switch (message.path("op").asString("")) {
            case "ping" -> session.offer(frames.pong());
            case "subscribe" ->
                channels(message)
                        .ifPresentOrElse(
                                channels -> subscribe(session, channels),
                                () -> session.offer(frames.error("INVALID_MESSAGE", List.of())));
            case "unsubscribe" ->
                channels(message)
                        .ifPresentOrElse(
                                channels -> channels.forEach(channel -> hub.unsubscribe(session, channel)),
                                () -> session.offer(frames.error("INVALID_MESSAGE", List.of())));
            default -> session.offer(frames.error("INVALID_MESSAGE", List.of()));
        }
    }

    private void subscribe(PushSession session, List<String> channels) {
        List<String> invalid = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        List<String> symbols = properties.getSubscriptions();
        for (String channel : channels) {
            if (!Channels.isSubscribable(channel, symbols)) {
                invalid.add(channel);
            } else if (!hub.subscribe(session, channel)) {
                rejected.add(channel);
            }
        }
        if (!invalid.isEmpty()) {
            session.offer(frames.error("INVALID_CHANNEL", invalid));
        }
        if (!rejected.isEmpty()) {
            session.offer(frames.error("TOO_MANY_CHANNELS", rejected));
        }
    }

    private static Optional<List<String>> channels(JsonNode message) {
        JsonNode channels = message.path("channels");
        if (!channels.isArray()) {
            return Optional.empty();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode channel : channels) {
            if (!channel.isString()) {
                return Optional.empty();
            }
            values.add(channel.asString());
        }
        return Optional.of(values);
    }
}
