package com.cryptotrading.marketdata.config;

import com.cryptotrading.marketdata.listener.AssetInvalidationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Redis Pub/Sub subscriptions of every instance. */
@Configuration(proxyBeanMethods = false)
public class RedisPubSubConfig {

    @Bean
    RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory, AssetInvalidationListener assetInvalidationListener) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(assetInvalidationListener, new ChannelTopic(RedisKeys.ASSET_INVALIDATE_CHANNEL));
        return container;
    }
}
