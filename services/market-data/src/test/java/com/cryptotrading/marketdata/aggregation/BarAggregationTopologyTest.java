package com.cryptotrading.marketdata.aggregation;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The 5m / 15m / 1h bars of the topology agree with an independent computation from the same minute bars: two hours
 * of random minutes in shuffled order, with duplicates (live + backfilled) and a late minute of a former leader.
 */
class BarAggregationTopologyTest {

    static final Instant START = Instant.parse("2026-12-07T10:00:00Z");
    static final Duration BACKFILL_MAX = Duration.ofHours(24);
    final AvroBarSerde serde = new AvroBarSerde();
    TopologyTestDriver driver;
    TestInputTopic<String, Bar> minutes;
    TestOutputTopic<String, Bar> aggregated;

    @BeforeEach
    void setUp() {
        StreamsBuilder builder = new StreamsBuilder();
        BarAggregationTopology.build(
                builder,
                serde,
                BarAggregationTopology.graceFor(BACKFILL_MAX),
                Clock.fixed(Instant.parse("2026-12-07T13:00:00Z"), ZoneOffset.UTC));
        Properties config = new Properties();
        config.put(StreamsConfig.APPLICATION_ID_CONFIG, "bars-test");
        config.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        config.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);
        driver = new TopologyTestDriver(builder.build(), config);
        minutes = driver.createInputTopic("md.bars.1m", Serdes.String().serializer(), serde.serializer());
        aggregated = driver.createOutputTopic("md.bars.agg", Serdes.String().deserializer(), serde.deserializer());
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    static Bar minute(String symbol, Instant start, Random random) {
        BigDecimal open = BigDecimal.valueOf(45000 + random.nextInt(1000), 1);
        BigDecimal close = BigDecimal.valueOf(45000 + random.nextInt(1000), 1);
        BigDecimal high = open.max(close).add(BigDecimal.valueOf(random.nextInt(50), 2));
        BigDecimal low = open.min(close).subtract(BigDecimal.valueOf(random.nextInt(50), 2));
        boolean quiet = random.nextInt(10) == 0;
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(start.plusSeconds(60))
                .setProducer("market-data")
                .setSymbol(symbol)
                .setTimeframe(Timeframe.M1)
                .setStartTime(start)
                .setOpen(open)
                .setHigh(high)
                .setLow(low)
                .setClose(close)
                .setVolume(quiet ? BigDecimal.ZERO : BigDecimal.valueOf(random.nextInt(100000), 5))
                .setVwap(quiet ? null : open.add(close).divide(BigDecimal.TWO, 18, RoundingMode.HALF_EVEN))
                .setTradeCount(quiet ? null : (long) random.nextInt(20))
                .build();
    }

    void send(Bar bar, long epoch) {
        RecordHeaders headers = new RecordHeaders();
        EventHeaders.setLeaderEpoch(headers, epoch);
        minutes.pipeInput(new TestRecord<>(bar.getSymbol(), bar, headers, bar.getStartTime()));
    }

    /** The last state of every aggregated bar, by symbol / timeframe / start. */
    Map<String, Bar> finalBars() {
        Map<String, Bar> last = new LinkedHashMap<>();
        for (Bar bar : aggregated.readValuesToList()) {
            last.put(bar.getSymbol() + " " + bar.getTimeframe() + " " + bar.getStartTime(), bar);
        }
        return last;
    }

    @Test
    void aggregatesAgreeWithTheMinuteBars() {
        Random random = new Random(7);
        List<Bar> twoHours = new ArrayList<>();
        for (String symbol : List.of("BTC/USD", "ETH/USD")) {
            for (int i = 0; i < 120; i++) {
                twoHours.add(minute(symbol, START.plusSeconds(60L * i), random));
            }
        }
        List<Bar> input = new ArrayList<>(twoHours);
        // Backfilled duplicates of 20 minutes (same values, other event ids) and shuffled order.
        for (int i = 0; i < 20; i++) {
            Bar original = twoHours.get(random.nextInt(twoHours.size()));
            input.add(Bar.newBuilder(original).setEventId(UUID.randomUUID()).build());
        }
        Collections.shuffle(input, random);
        input.forEach(bar -> send(bar, 3));
        // A late minute of the former leader with absurd values: dropped by the epoch filter.
        Bar stale = Bar.newBuilder(twoHours.getFirst())
                .setHigh(new BigDecimal("999999"))
                .build();
        send(stale, 2);

        Map<String, Bar> actual = finalBars();

        Map<String, Bar> expected = expected(twoHours);
        assertThat(actual.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
        // 2 symbols x (24 + 8 + 2) windows.
        assertThat(actual).hasSize(68);
        for (Map.Entry<String, Bar> entry : expected.entrySet()) {
            Bar want = entry.getValue();
            Bar got = actual.get(entry.getKey());
            assertThat(got.getOpen()).as(entry.getKey()).isEqualByComparingTo(want.getOpen());
            assertThat(got.getHigh()).as(entry.getKey()).isEqualByComparingTo(want.getHigh());
            assertThat(got.getLow()).as(entry.getKey()).isEqualByComparingTo(want.getLow());
            assertThat(got.getClose()).as(entry.getKey()).isEqualByComparingTo(want.getClose());
            assertThat(got.getVolume()).as(entry.getKey()).isEqualByComparingTo(want.getVolume());
            assertThat(got.getTradeCount()).as(entry.getKey()).isEqualTo(want.getTradeCount());
            if (want.getVwap() == null) {
                assertThat(got.getVwap()).as(entry.getKey()).isNull();
            } else {
                assertThat(got.getVwap()).as(entry.getKey()).isEqualByComparingTo(want.getVwap());
            }
        }
    }

    @Test
    void aggregatedBarsDoNotCarryTheLeaderHeadersOfTheirMinutes() {
        Bar bar = minute("BTC/USD", START, new Random(2));
        RecordHeaders headers = new RecordHeaders();
        EventHeaders.setLeaderEpoch(headers, 9);
        EventHeaders.markBackfill(headers);
        headers.add(
                "traceparent",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        minutes.pipeInput(new TestRecord<>("BTC/USD", bar, headers, START));

        List<TestRecord<String, Bar>> records = aggregated.readRecordsToList();

        assertThat(records).hasSize(3).allSatisfy(record -> {
            assertThat(EventHeaders.leaderEpoch(record.headers())).isEmpty();
            assertThat(EventHeaders.isBackfill(record.headers())).isFalse();
            assertThat(EventHeaders.traceParent(record.headers())).isPresent();
        });
    }

    @Test
    void theOpenBarIsUpdatedWithEveryMinute() {
        Random random = new Random(1);
        send(minute("SOL/USD", START, random), 1);
        send(minute("SOL/USD", START.plusSeconds(60), random), 1);

        List<Bar> fiveMinute = aggregated.readValuesToList().stream()
                .filter(bar -> bar.getTimeframe() == Timeframe.M5)
                .toList();

        assertThat(fiveMinute).hasSize(2);
        assertThat(fiveMinute).allSatisfy(bar -> assertThat(bar.getStartTime()).isEqualTo(START));
        assertThat(fiveMinute.getLast().getProducer()).isEqualTo("market-data");
    }

    /** Straightforward computation per window, independent of BarWindow. */
    static Map<String, Bar> expected(List<Bar> minutes) {
        Map<String, Bar> result = new TreeMap<>();
        for (Timeframe timeframe : List.of(Timeframe.M5, Timeframe.M15, Timeframe.H1)) {
            long size = switch (timeframe) {
                case M5 -> 5;
                case M15 -> 15;
                default -> 60;
            };
            Map<String, List<Bar>> windows = new TreeMap<>();
            for (Bar bar : minutes) {
                long epochMinute = bar.getStartTime().getEpochSecond() / 60;
                Instant windowStart = Instant.ofEpochSecond(epochMinute / size * size * 60);
                windows.computeIfAbsent(bar.getSymbol() + " " + timeframe + " " + windowStart, k -> new ArrayList<>())
                        .add(bar);
            }
            for (Map.Entry<String, List<Bar>> window : windows.entrySet()) {
                List<Bar> bars = new ArrayList<>(window.getValue());
                bars.sort((a, b) -> a.getStartTime().compareTo(b.getStartTime()));
                BigDecimal volume = bars.stream().map(Bar::getVolume).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal weighted = BigDecimal.ZERO;
                BigDecimal weightedVolume = BigDecimal.ZERO;
                Long trades = null;
                for (Bar bar : bars) {
                    if (bar.getVwap() != null) {
                        weighted = weighted.add(bar.getVwap().multiply(bar.getVolume()));
                        weightedVolume = weightedVolume.add(bar.getVolume());
                    }
                    if (bar.getTradeCount() != null) {
                        trades = (trades == null ? 0 : trades) + bar.getTradeCount();
                    }
                }
                Bar first = bars.getFirst();
                result.put(
                        window.getKey(),
                        Bar.newBuilder(first)
                                .setTimeframe(timeframe)
                                .setClose(bars.getLast().getClose())
                                .setHigh(bars.stream()
                                        .map(Bar::getHigh)
                                        .max(BigDecimal::compareTo)
                                        .orElseThrow())
                                .setLow(bars.stream()
                                        .map(Bar::getLow)
                                        .min(BigDecimal::compareTo)
                                        .orElseThrow())
                                .setVolume(volume)
                                .setVwap(
                                        weightedVolume.signum() == 0
                                                ? null
                                                : weighted.divide(weightedVolume, 18, RoundingMode.HALF_EVEN))
                                .setTradeCount(trades)
                                .build());
            }
        }
        return result;
    }

    /**
     * P3-T12: after a long outage the new leader's live bars (or the backfill of another symbol on the same
     * partition) move the stream time to "now" before the oldest backfilled minutes arrive. With a grace shorter than
     * the backfill limit those minutes were dropped as expired; now every minute within the limit is aggregated.
     */
    @Test
    void aBackfillAsOldAsTheLimitIsAggregatedAfterNewerBars() {
        Instant now = START.plus(BACKFILL_MAX).plus(Duration.ofMinutes(37));
        Random random = new Random(11);
        send(minute("ETH/USD", now, random), 1);
        Instant oldest = now.minus(BACKFILL_MAX);
        for (int i = 0; i < 90; i++) {
            send(minute("DOGE/USD", oldest.plus(Duration.ofMinutes(i)), random), 1);
        }

        Map<String, Bar> bars = finalBars();
        // The hour of the oldest minute (10:00-11:00 on the previous day), and its first 5m bar (10:35).
        assertThat(bars).containsKey("DOGE/USD H1 " + START);
        assertThat(bars).containsKey("DOGE/USD M5 " + START.plus(Duration.ofMinutes(35)));
        assertThat(bars).containsKey("DOGE/USD H1 " + START.plus(Duration.ofHours(1)));
    }

    @Test
    void graceCoversTheBackfillLimitAndTheLargestWindow() {
        assertThat(BarAggregationTopology.graceFor(Duration.ofHours(24))).isEqualTo(Duration.ofHours(25));
    }
}
