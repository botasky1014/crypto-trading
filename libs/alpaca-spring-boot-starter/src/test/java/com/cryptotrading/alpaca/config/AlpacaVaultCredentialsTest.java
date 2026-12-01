package com.cryptotrading.alpaca.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class AlpacaVaultCredentialsTest {

    private final StandardEnvironment environment = new StandardEnvironment();

    @Test
    void fieldsOfTheVaultSecretBecomeAlpacaProperties() {
        add("vault", Map.of("key-id", "PKFROMVAULT", "secret-key", "from-vault"));

        AlpacaProperties properties = bind();

        assertThat(properties.getKeyId()).isEqualTo("PKFROMVAULT");
        assertThat(properties.getSecretKey()).isEqualTo("from-vault");
    }

    @Test
    void directlySetPropertiesWin() {
        add("vault", Map.of("key-id", "PKFROMVAULT", "secret-key", "from-vault"));
        add("test", Map.of("alpaca.key-id", "PKTEST", "alpaca.secret-key", "from-test"));

        AlpacaProperties properties = bind();

        assertThat(properties.getKeyId()).isEqualTo("PKTEST");
        assertThat(properties.getSecretKey()).isEqualTo("from-test");
    }

    @Test
    void withoutTheSecretTheCredentialsAreEmpty() {
        AlpacaProperties properties = bind();

        assertThat(properties.getKeyId()).isEmpty();
        assertThat(properties.getSecretKey()).isEmpty();
    }

    private void add(String name, Map<String, Object> values) {
        environment.getPropertySources().addFirst(new MapPropertySource(name, values));
    }

    private AlpacaProperties bind() {
        new AlpacaVaultCredentials().postProcessEnvironment(environment, new SpringApplication());
        return Binder.get(environment).bindOrCreate(AlpacaProperties.PREFIX, AlpacaProperties.class);
    }
}
