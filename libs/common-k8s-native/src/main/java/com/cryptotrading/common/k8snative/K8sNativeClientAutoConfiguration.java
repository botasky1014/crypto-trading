package com.cryptotrading.common.k8snative;

import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnCloudPlatform;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * A Kubernetes client for the application's beans that lives as long as they do (k8s-native profile, P9-T08).
 *
 * <p>With the config data import {@code kubernetes:}, Spring Cloud Kubernetes 5.0.5 creates its client while the
 * environment is prepared, registers it as the singleton {@value #BOOTSTRAP_CLIENT} and closes it on {@code
 * ContextClosedEvent}, before the Lifecycle beans stop and before any bean is destroyed. Fabric8AutoConfiguration
 * creates its client only if none exists, so the leader initiator, the config watchers and the load balancer all use
 * that one, and whatever they do at shutdown fails silently: in particular the leader initiator cannot release the
 * Lease in its {@code @PreDestroy}, and a planned handover waits for the Lease to expire (measured: about 10.8 s
 * instead of a fraction of a second, docs/experiments/k8s-native.md).
 *
 * <p>This client is primary, so those beans get it; the context closes it after them (it is a dependency), while the
 * bootstrap client is left to the config data loader.
 */
@AutoConfiguration
@ConditionalOnCloudPlatform(CloudPlatform.KUBERNETES)
@ConditionalOnBean(name = K8sNativeClientAutoConfiguration.BOOTSTRAP_CLIENT)
public class K8sNativeClientAutoConfiguration {

    /** Bean name of the client that Fabric8ConfigDataLocationResolver registers. */
    static final String BOOTSTRAP_CLIENT = "configKubernetesClient";

    @Bean(destroyMethod = "close")
    @Primary
    KubernetesClient applicationKubernetesClient(Config config) {
        return new KubernetesClientBuilder().withConfig(config).build();
    }
}
