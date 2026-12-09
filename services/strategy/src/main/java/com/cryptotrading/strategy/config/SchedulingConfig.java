package com.cryptotrading.strategy.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The shard scheduler's rebalance (scheduler/ShardScheduler, P7-T05). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {}
