package com.cryptotrading.order.listener;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import com.cryptotrading.order.service.TradeUpdateService;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * The platform account's trade updates connection (design.md 5.3.5, A2): only the leader of role
 * {@code order-trade-updates} holds it, opened when this instance becomes leader and closed when it stops being
 * leader. Updates are handed from the stream's thread to one worker thread, which applies them in the order they
 * arrived (each in its own transaction); what is missed while no instance is leader, or fails here, is caught up by
 * the open orders poll (P5-T07).
 */
@Component
public class TradeUpdatesListener {

    private static final Logger log = LoggerFactory.getLogger(TradeUpdatesListener.class);

    private final TradeUpdatesStream stream;
    private final TradeUpdateService service;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "trade-updates-worker");
        thread.setDaemon(true);
        return thread;
    });

    public TradeUpdatesListener(TradeUpdatesStream stream, TradeUpdateService service) {
        this.stream = stream;
        this.service = service;
        stream.addListener(this::onTradeUpdate);
    }

    @EventListener
    public void onLeaderGranted(LeaderGrantedEvent event) {
        stream.start();
        log.info("Trade updates stream opened (leader epoch {})", event.epoch());
    }

    @EventListener
    public void onLeaderRevoked(LeaderRevokedEvent event) {
        stream.stop();
        log.info("Trade updates stream closed (leader epoch {} ended)", event.epoch());
    }

    /** On the stream's thread: only queues the update. */
    void onTradeUpdate(TradeUpdate update) {
        worker.execute(() -> service.handle(update));
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        worker.shutdown();
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
            log.warn("Trade updates still queued at shutdown were dropped; the open orders poll catches up");
            worker.shutdownNow();
        }
    }
}
