package com.cryptotrading.account.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@link ConfigAdminProperties}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ConfigAdminProperties.class)
class ConfigAdminConfig {}
