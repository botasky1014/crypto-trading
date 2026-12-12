package com.cryptotrading.common.k8snative;

import static org.assertj.core.api.Assertions.assertThat;

import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class K8sNativeClientAutoConfigurationTest {

    private final Config config = new ConfigBuilder(Config.empty())
            .withMasterUrl("https://127.0.0.1:1")
            .build();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(K8sNativeClientAutoConfiguration.class))
            .withPropertyValues("spring.main.cloud-platform=kubernetes")
            .withBean(Config.class, () -> config);

    @Test
    void addsAPrimaryClientBesideTheBootstrapOne() {
        KubernetesClient bootstrap =
                new KubernetesClientBuilder().withConfig(config).build();
        AtomicReference<KubernetesClient> application = new AtomicReference<>();
        runner.withBean(K8sNativeClientAutoConfiguration.BOOTSTRAP_CLIENT, KubernetesClient.class, () -> bootstrap)
                .run(context -> {
                    KubernetesClient primary = context.getBean(KubernetesClient.class);
                    assertThat(primary).isNotSameAs(bootstrap);
                    assertThat(context).hasBean("applicationKubernetesClient");
                    application.set(primary);
                });
        // The context closes its own client; the bootstrap one is not its to close.
        assertThat(application.get().getHttpClient().isClosed()).isTrue();
        bootstrap.close();
    }

    @Test
    void staysAwayWithoutTheConfigDataClient() {
        runner.run(context -> assertThat(context).doesNotHaveBean(KubernetesClient.class));
    }

    @Test
    void staysAwayOutsideKubernetes() {
        runner.withPropertyValues("spring.main.cloud-platform=none")
                .withBean(
                        K8sNativeClientAutoConfiguration.BOOTSTRAP_CLIENT,
                        KubernetesClient.class,
                        () -> new KubernetesClientBuilder().withConfig(config).build())
                .run(context -> assertThat(context).doesNotHaveBean("applicationKubernetesClient"));
    }
}
