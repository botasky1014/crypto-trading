package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.common.mybatis.outbox.OutboxRecord;
import com.cryptotrading.common.mybatis.outbox.OutboxStore;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers the messages of table {@code outbox} to Kafka (P4-T01). One thread per instance; any number of
 * instances can run at the same time.
 *
 * <p>Each poll is one database transaction: lock up to {@code batch-size} due messages with {@code FOR UPDATE
 * SKIP LOCKED} (other instances take the next ones), send them, mark the delivered ones {@code SENT} and give the
 * failed ones their next attempt time (exponential backoff, retried forever). A crash before the commit leaves the
 * messages pending, so they are sent again: delivery is at least once and consumers deduplicate by {@code
 * eventId}.
 *
 * <p>Order per topic and key: a batch holds the first pending message of each of its keys and the ones after it
 * (see {@link OutboxStore#claim}), so one key is never sent by two instances at once, while different keys spread
 * over the instances. Messages of one key are sent one after another; after a failure the rest of that key waits
 * for the retry.
 *
 * <p>Starts only when the service has the store's table ({@code outbox}, or {@code audit_outbox} for common-audit)
 * and {@code crypto-trading.outbox.enabled} is not {@code false}. One dispatcher per table.
 */
public class OutboxDispatcher implements SmartLifecycle, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    /** Rows deleted per statement by the cleanup. */
    static final int CLEANUP_CHUNK = 5000;

    private final OutboxStore store;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, Object> template;
    private final OutboxTracing tracing;
    private final OutboxMetrics metrics;
    private final OutboxProperties properties;

    private final Object lifecycle = new Object();
    private @Nullable ScheduledExecutorService executor;
    private volatile boolean running;
    private long nextCleanupNanos;
    private long nextStatsNanos;

    OutboxDispatcher(
            OutboxStore store,
            TransactionTemplate transaction,
            KafkaTemplate<String, Object> template,
            OutboxTracing tracing,
            OutboxMetrics metrics,
            OutboxProperties properties) {
        this.store = store;
        this.transaction = transaction;
        this.template = template;
        this.tracing = tracing;
        this.metrics = metrics;
        this.properties = properties;
    }

    @Override
    public void start() {
        synchronized (lifecycle) {
            if (running) {
                return;
            }
            if (!properties.enabled()) {
                log.info("Outbox dispatcher of {} disabled ({}.enabled=false)", store.table(), OutboxProperties.PREFIX);
                return;
            }
            if (!store.tableExists()) {
                log.info("No table {} in this service, its outbox dispatcher not started", store.table());
                return;
            }
            long now = System.nanoTime();
            // First cleanup a minute after startup, not during it.
            nextCleanupNanos = now + Duration.ofMinutes(1).toNanos();
            nextStatsNanos = now;
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "outbox-dispatcher-" + store.table());
                thread.setDaemon(true);
                return thread;
            });
            executor = scheduler;
            running = true;
            var _ = scheduler.scheduleWithFixedDelay(
                    this::poll, 0, properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
            log.info(
                    "Outbox dispatcher of {} started (poll {}, batch {})",
                    store.table(),
                    properties.pollInterval(),
                    properties.batchSize());
        }
    }

    @Override
    public void stop() {
        synchronized (lifecycle) {
            ScheduledExecutorService scheduler = executor;
            running = false;
            executor = null;
            if (scheduler == null) {
                return;
            }
            scheduler.shutdown();
            try {
                // The current batch finishes (its sends are bounded by send-timeout) and commits.
                long waitMillis = properties.sendTimeout().multipliedBy(2).toMillis();
                if (!scheduler.awaitTermination(waitMillis, TimeUnit.MILLISECONDS)) {
                    scheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                scheduler.shutdownNow();
                Thread.currentThread().interrupt();
            }
            log.info("Outbox dispatcher of {} stopped", store.table());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Closes the dispatcher's own producer. */
    @Override
    public void destroy() {
        template.destroy();
    }

    private void poll() {
        try {
            // A full batch means there is probably more: go on without waiting.
            while (running && dispatchOnce() >= properties.batchSize()) {
                // next batch
            }
            long now = System.nanoTime();
            if (now - nextStatsNanos >= 0) {
                nextStatsNanos = now + properties.statsInterval().toNanos();
                metrics.update(store.stats(properties.alertAttempts()));
            }
            if (now - nextCleanupNanos >= 0) {
                nextCleanupNanos = now + properties.cleanupInterval().toNanos();
                cleanup();
            }
        } catch (RuntimeException e) {
            // Database or Kafka unavailable: try again at the next poll.
            log.warn("Outbox poll of {} failed: {}", store.table(), e.toString());
        }
    }

    /** Deletes delivered messages older than the retention. */
    int cleanup() {
        int total = 0;
        int deleted;
        do {
            deleted = store.deleteSent(properties.retention(), CLEANUP_CHUNK);
            total += deleted;
        } while (deleted == CLEANUP_CHUNK && running);
        if (total > 0) {
            log.info("Deleted {} delivered messages of {} older than {}", total, store.table(), properties.retention());
        }
        return total;
    }

    /**
     * Locks, sends and marks one batch in one transaction.
     *
     * @return messages locked (delivered or failed); 0 when nothing was due
     */
    int dispatchOnce() {
        Integer locked = transaction.execute(status -> {
            List<OutboxRecord> batch = store.claim(properties.batchSize());
            if (!batch.isEmpty()) {
                send(batch);
            }
            return batch.size();
        });
        return locked == null ? 0 : locked;
    }

    private void send(List<OutboxRecord> batch) {
        Map<String, Deque<OutboxRecord>> byKey = new LinkedHashMap<>();
        for (OutboxRecord record : batch) {
            byKey.computeIfAbsent(record.topic() + '\u0000' + record.key(), k -> new ArrayDeque<>())
                    .add(record);
        }
        List<Long> sent = new ArrayList<>();
        Map<OutboxRecord, String> failed = new LinkedHashMap<>();
        // Missing topics or topics without metadata: further sends would fail the same way (or block for
        // max.block.ms each).
        Map<String, String> unavailable = new LinkedHashMap<>();

        // Rounds: the next message of every key at once, so messages of one key never overtake each other.
        while (!byKey.isEmpty()) {
            Map<OutboxRecord, CompletableFuture<SendResult<String, Object>>> round = new LinkedHashMap<>();
            Iterator<Deque<OutboxRecord>> queues = byKey.values().iterator();
            while (queues.hasNext()) {
                Deque<OutboxRecord> queue = queues.next();
                OutboxRecord head = queue.getFirst();
                String reason = unavailable.get(head.topic());
                if (reason != null) {
                    failed.put(head, reason);
                    queues.remove();
                    continue;
                }
                CompletableFuture<SendResult<String, Object>> future = sendOne(head);
                round.put(head, future);
                if (future.isCompletedExceptionally() && isTopicUnavailable(future)) {
                    unavailable.put(head.topic(), errorText(future));
                }
            }
            Set<String> doneKeys = new HashSet<>();
            for (Map.Entry<OutboxRecord, CompletableFuture<SendResult<String, Object>>> entry : round.entrySet()) {
                OutboxRecord record = entry.getKey();
                String key = record.topic() + '\u0000' + record.key();
                String error = await(entry.getValue());
                if (error == null) {
                    sent.add(record.id());
                    metrics.sent(record.topic());
                    Deque<OutboxRecord> queue = byKey.get(key);
                    if (queue != null) {
                        queue.removeFirst();
                        if (queue.isEmpty()) {
                            doneKeys.add(key);
                        }
                    }
                } else {
                    // The rest of this key waits for the retry of this message.
                    failed.put(record, error);
                    doneKeys.add(key);
                }
            }
            doneKeys.forEach(byKey::remove);
        }

        store.markSent(sent);
        failed.forEach(this::markFailed);
    }

    private CompletableFuture<SendResult<String, Object>> sendOne(OutboxRecord record) {
        try {
            Object value = AvroPayloads.decode(
                    record.message().payloadType(), record.message().payload());
            RecordHeaders headers = new RecordHeaders();
            record.headers().forEach((name, text) -> headers.add(name, text.getBytes(StandardCharsets.UTF_8)));
            ProducerRecord<String, Object> producerRecord =
                    new ProducerRecord<>(record.topic(), null, record.key(), value, headers);
            return tracing.send(record.headers(), () -> template.send(producerRecord));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private @Nullable String await(CompletableFuture<?> future) {
        try {
            // The producer gives up after send-timeout (delivery.timeout.ms); the margin is for the callback.
            future.get(properties.sendTimeout().plusSeconds(5).toMillis(), TimeUnit.MILLISECONDS);
            return null;
        } catch (ExecutionException e) {
            return describe(e.getCause() == null ? e : e.getCause());
        } catch (TimeoutException e) {
            future.cancel(false);
            return "send timed out after " + properties.sendTimeout();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    private void markFailed(OutboxRecord record, String error) {
        int attempts = record.attempts() + 1;
        Duration delay = properties.backoff(attempts);
        store.markFailed(record.id(), delay, error);
        metrics.failed(record.topic());
        if (attempts == properties.alertAttempts()) {
            log.error(
                    "Outbox message {} to {} (key {}) failed {} times and is stuck, retrying every {} at most: {}",
                    record.id(),
                    record.topic(),
                    record.key(),
                    attempts,
                    properties.maxBackoff(),
                    error);
        } else {
            log.warn(
                    "Outbox message {} to {} (key {}) failed (attempt {}), retry in {}: {}",
                    record.id(),
                    record.topic(),
                    record.key(),
                    attempts,
                    delay,
                    error);
        }
    }

    /** The topic is missing or its metadata cannot be fetched: every message to it would fail the same way. */
    private static boolean isTopicUnavailable(CompletableFuture<?> future) {
        Throwable root = rootCause(future.exceptionNow());
        return root instanceof org.apache.kafka.common.errors.TimeoutException
                || root instanceof org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
    }

    private static String errorText(CompletableFuture<?> future) {
        return describe(future.exceptionNow());
    }

    private static String describe(Throwable error) {
        Throwable root = rootCause(error);
        return root.equals(error) ? error.toString() : error + " (cause: " + root + ")";
    }

    private static Throwable rootCause(Throwable error) {
        Throwable current = error;
        Set<Throwable> seen = new HashSet<>();
        while (current.getCause() != null && seen.add(current)) {
            current = current.getCause();
        }
        return current;
    }
}
