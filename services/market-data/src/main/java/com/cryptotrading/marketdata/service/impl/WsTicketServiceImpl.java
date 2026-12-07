package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.config.RedisKeys;
import com.cryptotrading.marketdata.model.dto.WsTicketResponse;
import com.cryptotrading.marketdata.service.WsTicketService;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Tickets in Redis {@code push:ticket:{ticket}} = user id with a TTL, so they work on every instance. Redeeming is
 * {@code GETDEL}: atomic, so a ticket opens one connection even when two arrive at the same moment.
 */
@Service
public class WsTicketServiceImpl implements WsTicketService {

    /** 32 random bytes, Base64 URL-safe without padding. */
    private static final int TICKET_BYTES = 32;

    private static final Pattern TICKET_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final Duration ttl;

    public WsTicketServiceImpl(StringRedisTemplate redis, MarketDataProperties properties) {
        this.redis = redis;
        this.ttl = properties.getPush().getTicketTtl();
    }

    @Override
    public WsTicketResponse issue(String userId) {
        byte[] bytes = new byte[TICKET_BYTES];
        random.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(RedisKeys.wsTicket(ticket), userId, ttl);
        return new WsTicketResponse(ticket, ttl.toSeconds());
    }

    @Override
    public Optional<String> redeem(String ticket) {
        if (!TICKET_FORMAT.matcher(ticket).matches()) {
            return Optional.empty();
        }
        return Optional.ofNullable(redis.opsForValue().getAndDelete(RedisKeys.wsTicket(ticket)));
    }
}
