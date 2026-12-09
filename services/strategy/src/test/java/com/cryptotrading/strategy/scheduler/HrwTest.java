package com.cryptotrading.strategy.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class HrwTest {

    static final int KEYS = 20_000;

    static List<String> members(int count) {
        // Random ids, like the leases (a new UUID per service instance start).
        return IntStream.range(0, count)
                .mapToObj(i -> new UUID(0x5eed0000L + i * 7919L, 0x1234_5678_9abcL * (i + 1)).toString())
                .toList();
    }

    static Map<Long, String> assign(List<String> members) {
        Map<Long, String> owners = new HashMap<>();
        for (long key = 1; key <= KEYS; key++) {
            owners.put(key, Hrw.owner(key, members));
        }
        return owners;
    }

    @Test
    void theOwnerDoesNotDependOnTheOrderOfTheMembers() {
        List<String> members = members(4);
        List<String> reversed = new ArrayList<>(members.reversed());

        assertThat(assign(reversed)).isEqualTo(assign(members));
        assertThat(Hrw.owner(42, List.of())).isNull();
    }

    @Test
    void keysAreSpreadEvenly() {
        List<String> members = members(4);
        Map<String, Integer> counts = new HashMap<>();
        assign(members).values().forEach(owner -> counts.merge(owner, 1, Integer::sum));

        assertThat(counts).hasSize(4);
        counts.values().forEach(count -> assertThat(count / (double) KEYS).isCloseTo(0.25, within(0.02)));
    }

    @Test
    void aNewMemberTakesAboutOneNthAndNothingElseMoves() {
        for (int n = 1; n <= 5; n++) {
            List<String> before = members(n);
            List<String> after = members(n + 1);
            String joined = after.getLast();
            Map<Long, String> old = assign(before);
            Map<Long, String> now = assign(after);

            long moved = old.keySet().stream()
                    .filter(key -> !old.get(key).equals(now.get(key)))
                    .count();
            // Every key that moved went to the new member; the share is close to 1 / (n + 1).
            old.keySet().stream()
                    .filter(key -> !old.get(key).equals(now.get(key)))
                    .forEach(key -> assertThat(now.get(key)).isEqualTo(joined));
            assertThat(moved / (double) KEYS).isCloseTo(1.0 / (n + 1), within(0.02));
        }
    }

    @Test
    void whenAMemberLeavesOnlyItsKeysMove() {
        List<String> before = members(4);
        String leaving = before.get(1);
        List<String> after = before.stream().filter(m -> !m.equals(leaving)).toList();
        Map<Long, String> old = assign(before);
        Map<Long, String> now = assign(after);

        old.forEach((key, owner) -> {
            if (!owner.equals(leaving)) {
                assertThat(now.get(key)).isEqualTo(owner);
            }
        });
    }

    @Test
    void ownedSplitsTheRunningInstancesWithoutOverlapOrGap() {
        List<String> members = members(3);
        List<RunningInstance> running = IntStream.rangeClosed(1, 300)
                .mapToObj(id -> new RunningInstance(id, "u", StrategyType.DCA, "BTC/USD", "{}", 1, Instant.EPOCH))
                .toList();
        Map<Long, Integer> seen = new HashMap<>();
        for (String member : members) {
            ShardScheduler.owned(running, new TreeSet<>(members), member)
                    .keySet()
                    .forEach(id -> seen.merge(id, 1, Integer::sum));
        }

        assertThat(seen).hasSize(300);
        assertThat(seen.values()).containsOnly(1);
    }
}
