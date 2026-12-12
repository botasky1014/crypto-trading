package com.cryptotrading.common.k8snative;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.mock.env.MockEnvironment;

class K8sNativeDefaultsTest {

    final K8sNativeDefaults defaults = new K8sNativeDefaults();

    @Test
    void withoutTheProfileTheCloudPlatformIsNoneSoKubernetesSupportIsOffEvenInAPod() {
        MockEnvironment environment = new MockEnvironment();

        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(CloudPlatform.getActive(environment)).isEqualTo(CloudPlatform.NONE);
        assertThat(environment.getProperty("spring.cloud.nacos.config.enabled")).isNull();
    }

    @Test
    void withTheProfileNacosIsOffAndTheKubernetesLoadBalancerUsesServices() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("mock", K8sNativeDefaults.PROFILE);

        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("spring.main.cloud-platform")).isNull();
        assertThat(environment.getProperty("spring.cloud.nacos.config.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("spring.cloud.nacos.discovery.enabled"))
                .isEqualTo("false");
        assertThat(environment.getProperty("spring.cloud.kubernetes.loadbalancer.mode"))
                .isEqualTo("SERVICE");
        assertThat(environment.getProperty("spring.cloud.kubernetes.reload.enabled"))
                .isEqualTo("true");
    }

    @Test
    void explicitSettingsWin() {
        MockEnvironment environment =
                new MockEnvironment().withProperty("spring.cloud.kubernetes.reload.mode", "polling");
        environment.setActiveProfiles(K8sNativeDefaults.PROFILE);

        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("spring.cloud.kubernetes.reload.mode"))
                .isEqualTo("polling");
    }
}
