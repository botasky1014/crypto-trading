package com.cryptotrading.common.k8snative;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Switches between the default platform (Nacos) and the {@code k8s-native} experiment (P9-T08), with the lowest
 * precedence, so explicit settings win.
 *
 * <ul>
 *   <li>Profile {@code k8s-native} not active: {@code spring.main.cloud-platform=none}. Spring Cloud Kubernetes only
 *       acts on the Kubernetes cloud platform, so none of it runs (no Kubernetes client, health indicator, load
 *       balancer, leader), also in a Pod of the default deployment. Spring Boot's own Kubernetes defaults are set
 *       explicitly elsewhere (probe groups: common-observability; forwarded headers: common-web).
 *   <li>Profile active: Nacos config and discovery off (the service imports ConfigMaps instead), the Kubernetes load
 *       balancer in SERVICE mode (an {@code lb://<name>} call goes to Kubernetes Service {@code <name>} of the same
 *       namespace, Kubernetes spreads it over the Pods), discovery client off (not needed in SERVICE mode), reload of
 *       changed ConfigMaps (informer, then a context refresh: the same {@code EnvironmentChangeEvent} as a Nacos
 *       change), and the old ConfigMap-based leader module off (market-data uses the Lease election).
 * </ul>
 *
 * <p>Runs right after the config data processor, when the profiles are known, and before Spring Cloud Alibaba's
 * check that a {@code nacos:} import exists (only made while Nacos config is enabled).
 */
public class K8sNativeDefaults implements EnvironmentPostProcessor, Ordered {

    /** The experiment's Spring profile (the library chart sets SPRING_PROFILES_INCLUDE). */
    public static final String PROFILE = "k8s-native";

    static final String PROPERTY_SOURCE_NAME = "k8sNativeDefaults";

    static final Map<String, Object> OFF = Map.of("spring.main.cloud-platform", "none");

    static final Map<String, Object> ON = on();

    private static Map<String, Object> on() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("spring.cloud.nacos.config.enabled", "false");
        map.put("spring.cloud.nacos.discovery.enabled", "false");
        map.put("spring.cloud.kubernetes.loadbalancer.mode", "SERVICE");
        map.put("spring.cloud.kubernetes.discovery.enabled", "false");
        map.put("spring.cloud.kubernetes.reload.enabled", "true");
        map.put("spring.cloud.kubernetes.reload.mode", "event");
        map.put("spring.cloud.kubernetes.reload.strategy", "refresh");
        map.put("spring.cloud.kubernetes.leader.enabled", "false");
        return Map.copyOf(map);
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            return;
        }
        Map<String, Object> defaults = environment.matchesProfiles(PROFILE) ? ON : OFF;
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, defaults));
    }

    @Override
    public int getOrder() {
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }
}
