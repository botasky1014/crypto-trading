package com.cryptotrading.marketdata.push;

import com.cryptotrading.marketdata.config.RedisKeys;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Private notifications (design.md 5.2.5): whoever has something for a user (order, ledger; from P4 / P5) publishes
 * the complete message, e.g. {@code {"ch":"user:orders","data":{...}}}, to Redis {@code push:user:{userId}}. This
 * instance listens on that channel while it holds a connection of the user and forwards every message, in order, to
 * all of the user's connections.
 */
@Component
public class UserChannelRelay implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(UserChannelRelay.class);

    private final Map<String, Set<PushSession>> byUser = new ConcurrentHashMap<>();
    private final RedisMessageListenerContainer container;
    private final JsonMapper json;

    public UserChannelRelay(RedisMessageListenerContainer container, JsonMapper json) {
        this.container = container;
        this.json = json;
    }

    void register(PushSession session) {
        byUser.compute(session.userId(), (user, set) -> {
            if (set == null) {
                set = ConcurrentHashMap.newKeySet();
                container.addMessageListener(this, new ChannelTopic(RedisKeys.userChannel(user)));
            }
            set.add(session);
            return set;
        });
    }

    void unregister(PushSession session) {
        byUser.computeIfPresent(session.userId(), (user, set) -> {
            set.remove(session);
            if (!set.isEmpty()) {
                return set;
            }
            container.removeMessageListener(this, new ChannelTopic(RedisKeys.userChannel(user)));
            return null;
        });
    }

    @Override
    public void onMessage(Message message, byte @Nullable [] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String userId = channel.substring(RedisKeys.USER_CHANNEL_PREFIX.length());
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        String pushChannel;
        try {
            JsonNode node = json.readTree(body);
            pushChannel = node.path("ch").asString("");
        } catch (JacksonException e) {
            log.warn("Dropping a message on {} that is not JSON: {}", channel, e.getOriginalMessage());
            return;
        }
        if (!pushChannel.startsWith(Channels.USER)) {
            log.warn("Dropping a message on {} whose channel '{}' is not a user channel", channel, pushChannel);
            return;
        }
        Set<PushSession> sessions = byUser.get(userId);
        if (sessions != null) {
            Frame frame = new Frame(pushChannel, body, Frame.Kind.USER, null, null);
            sessions.forEach(session -> session.offer(frame));
        }
    }
}
