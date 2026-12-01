package com.cryptotrading.alpaca.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.vault.VaultContainer;

/**
 * The platform key reaches {@link AlpacaProperties} only through Spring Cloud Vault (design.md 8.3),
 * set up like scripts/vault-init.sh: KV v2 secret, read-only policy, one AppRole per service.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class VaultCredentialsTest {

    private static final String KEY_ID = "PKVAULTKEYID000000001";
    private static final String SECRET_KEY = "vault-secret-key-must-never-be-logged";
    private static final String IMPORT = "vault://secret/crypto-trading/alpaca";

    @Container
    @SuppressWarnings("resource") // closed by the Testcontainers extension
    static final VaultContainer<?> VAULT = new VaultContainer<>("hashicorp/vault:2.2.2")
            .withVaultToken("root-token")
            .withCopyToContainer(
                    Transferable.of("path \"secret/data/crypto-trading/alpaca\" { capabilities = [\"read\"] }"),
                    "/tmp/order.hcl")
            .withInitCommand(
                    "kv put secret/crypto-trading/alpaca key-id=" + KEY_ID + " secret-key=" + SECRET_KEY,
                    "policy write order /tmp/order.hcl",
                    "auth enable approle",
                    "write auth/approle/role/order token_policies=order",
                    "write auth/approle/role/order/role-id role_id=order-role",
                    "write auth/approle/role/order/custom-secret-id secret_id=order-secret",
                    "write auth/approle/role/account token_policies=",
                    "write auth/approle/role/account/role-id role_id=account-role",
                    "write auth/approle/role/account/custom-secret-id secret_id=account-secret");

    @Test
    void serviceWithTheReadPolicyGetsTheKeyFromVault(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start(
                "order-role",
                "order-secret",
                "--logging.level.org.springframework.vault=DEBUG",
                "--logging.level.org.springframework.cloud.vault=DEBUG")) {
            AlpacaProperties properties = context.getBean(AlpacaProperties.class);
            assertThat(properties.getKeyId()).isEqualTo(KEY_ID);
            assertThat(properties.getSecretKey()).isEqualTo(SECRET_KEY);
            assertThat(context.getBean(AlpacaLiveGuard.class)).isNotNull();
        }
        assertThat(output).doesNotContain(SECRET_KEY);
    }

    /**
     * Spring Cloud Vault is not fail-fast: the 403 is logged and the import yields nothing, then the live
     * guard stops the startup because the key is missing.
     */
    @Test
    void serviceWithoutThePolicyCannotStart(CapturedOutput output) {
        assertThatThrownBy(() -> start("account-role", "account-secret").close())
                .rootCause()
                .isInstanceOf(AlpacaLiveEndpointException.class)
                .hasMessageContaining("alpaca.key-id is not set");
        assertThat(output).contains("403 Forbidden").doesNotContain(SECRET_KEY);
    }

    @Test
    void wrongSecretIdCannotStart(CapturedOutput output) {
        assertThatThrownBy(() -> start("order-role", "wrong-secret").close())
                .rootCause()
                .isInstanceOf(AlpacaLiveEndpointException.class);
        assertThat(output).contains("invalid role or secret ID");
    }

    /**
     * Without Vault (tests, alpaca-mock) the properties are set directly. Spring Cloud Vault comes with the
     * starter and needs a token otherwise, so it is switched off.
     */
    @Test
    void withoutTheVaultImportPropertiesAreSetDirectly() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(TestApplication.class)
                .web(WebApplicationType.NONE)
                .run(
                        "--spring.cloud.vault.enabled=false",
                        "--alpaca.key-id=PKDIRECT",
                        "--alpaca.secret-key=direct",
                        "--alpaca.trading-url=http://localhost:8099")) {
            assertThat(context.getBean(AlpacaProperties.class).getKeyId()).isEqualTo("PKDIRECT");
        }
    }

    private static ConfigurableApplicationContext start(String roleId, String secretId, String... extraArgs) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.import=" + IMPORT,
                "--spring.cloud.vault.uri=" + VAULT.getHttpHostAddress(),
                "--spring.cloud.vault.authentication=APPROLE",
                "--spring.cloud.vault.app-role.role-id=" + roleId,
                "--spring.cloud.vault.app-role.secret-id=" + secretId));
        args.addAll(List.of(extraArgs));
        return new SpringApplicationBuilder(TestApplication.class)
                .web(WebApplicationType.NONE)
                .run(args.toArray(String[]::new));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApplication {}
}
