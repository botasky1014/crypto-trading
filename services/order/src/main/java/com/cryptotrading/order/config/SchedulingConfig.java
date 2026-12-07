package com.cryptotrading.order.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Scheduled jobs (job/). The submit dispatcher runs on every instance; ShedLock comes with the jobs that need it. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {}
