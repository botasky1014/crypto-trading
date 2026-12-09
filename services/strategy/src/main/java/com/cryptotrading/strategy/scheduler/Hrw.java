package com.cryptotrading.strategy.scheduler;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import org.jspecify.annotations.Nullable;

/**
 * Rendezvous (highest random weight) hashing (design.md 5.7.2): each strategy instance goes to the service instance
 * with the highest weight for the pair. Every service instance computes the same owner from the same member list, and
 * a member joining or leaving moves only the strategy instances it wins or held (about 1/N of them).
 */
public final class Hrw {

    private Hrw() {}

    /** The member that owns {@code key}; null when there are no members. Ties go to the smaller member id. */
    public static @Nullable String owner(long key, Collection<String> members) {
        String best = null;
        long bestWeight = 0;
        for (String member : members) {
            long weight = weight(member, key);
            if (best == null
                    || Long.compareUnsigned(weight, bestWeight) > 0
                    || (weight == bestWeight && member.compareTo(best) < 0)) {
                best = member;
                bestWeight = weight;
            }
        }
        return best;
    }

    /** Weight of a (member, key) pair: a 64-bit hash, stable across processes and JVMs. */
    static long weight(String member, long key) {
        return mix(fnv1a(member) ^ mix(key));
    }

    /** FNV-1a 64 over the UTF-8 bytes. */
    static long fnv1a(String value) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    /** SplitMix64 finalizer: spreads every input bit over the whole result. */
    static long mix(long value) {
        long z = value + 0x9e3779b97f4a7c15L;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
