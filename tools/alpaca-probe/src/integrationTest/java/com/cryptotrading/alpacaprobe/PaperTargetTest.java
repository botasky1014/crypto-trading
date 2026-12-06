package com.cryptotrading.alpacaprobe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.alpaca.config.AlpacaLiveEndpointException;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpacaprobe.config.ProbeTarget;
import com.cryptotrading.alpacaprobe.controller.ProbeCommands;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.vault.VaultContainer;

/**
 * {@code --target=paper}: the key comes from Vault through the AppRole {@code probe} (set up like
 * scripts/vault-init.sh), and the starter's live guard still applies. No command runs, so nothing
 * connects to Alpaca; only the {@code target} command, which makes no request, is called.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PaperTargetTest {

    private static final String KEY_ID = "PKPROBEVAULTKEY00001";
    private static final String SECRET_KEY = "probe-vault-secret-must-never-be-logged";

    @Container
    @SuppressWarnings("resource") // closed by the Testcontainers extension
    static final VaultContainer<?> VAULT = new VaultContainer<>("hashicorp/vault:2.2.2")
            .withVaultToken("root-token")
            .withCopyToContainer(
                    Transferable.of("path \"secret/data/crypto-trading/alpaca\" { capabilities = [\"read\"] }"),
                    "/tmp/probe.hcl")
            .withInitCommand(
                    "kv put secret/crypto-trading/alpaca key-id=" + KEY_ID + " secret-key=" + SECRET_KEY,
                    "policy write probe /tmp/probe.hcl",
                    "auth enable approle",
                    "write auth/approle/role/probe token_policies=probe",
                    "write auth/approle/role/probe/role-id role_id=probe-role",
                    "write auth/approle/role/probe/custom-secret-id secret_id=probe-secret",
                    "write auth/approle/role/account token_policies=",
                    "write auth/approle/role/account/role-id role_id=account-role",
                    "write auth/approle/role/account/custom-secret-id secret_id=account-secret");

    @Test
    void readsTheKeyFromVaultAndUsesThePaperEndpoints(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("probe-role", "probe-secret")) {
            assertThat(context.getBean(ProbeTarget.class)).isEqualTo(ProbeTarget.PAPER);
            AlpacaProperties properties = context.getBean(AlpacaProperties.class);
            assertThat(properties.getKeyId()).isEqualTo(KEY_ID);
            assertThat(properties.getSecretKey()).isEqualTo(SECRET_KEY);
            assertThat(properties.getTradingUrl()).isEqualTo(URI.create("https://paper-api.alpaca.markets"));
            assertThat(properties.getTradeUpdatesStreamUrl())
                    .isEqualTo(URI.create("wss://paper-api.alpaca.markets/stream"));
            assertThat(context.getBean(ProbeCommands.class).target())
                    .startsWith("paper (trading https://paper-api.alpaca.markets")
                    .endsWith("key PKPR****)");
        }
        assertThat(output).doesNotContain(SECRET_KEY);
    }

    @Test
    void isGuardedAgainstLiveEndpoints() {
        assertThatThrownBy(() -> start("probe-role", "probe-secret", "--alpaca.trading-url=https://api.alpaca.markets"))
                .hasRootCauseInstanceOf(AlpacaLiveEndpointException.class)
                .rootCause()
                .hasMessageContaining("api.alpaca.markets");
    }

    @Test
    void anAppRoleWithoutTheReadPolicyCannotStart(CapturedOutput output) {
        assertThatThrownBy(() -> start("account-role", "account-secret").close())
                .isInstanceOf(Exception.class);
        assertThat(output).contains("403").doesNotContain(SECRET_KEY);
    }

    @Test
    void aWrongSecretIdCannotStart(CapturedOutput output) {
        assertThatThrownBy(() -> start("probe-role", "wrong-secret").close()).isInstanceOf(Exception.class);
        assertThat(output).contains("invalid role or secret ID");
    }

    @Test
    void stopsWhenVaultIsNotReachable() {
        assertThatThrownBy(() -> startAt("http://127.0.0.1:1", "probe-role", "probe-secret")
                        .close())
                .isInstanceOf(Exception.class)
                .rootCause()
                .hasMessageContaining("Connection refused");
    }

    private static ConfigurableApplicationContext start(String roleId, String secretId, String... more) {
        return startAt(VAULT.getHttpHostAddress(), roleId, secretId, more);
    }

    /** Each property only once: Spring joins repeated command line properties with commas. */
    private static ConfigurableApplicationContext startAt(
            String vaultAddress, String roleId, String secretId, String... more) {
        List<String> args = new ArrayList<>(List.of(
                "--target=paper",
                "--VAULT_ADDR=" + vaultAddress,
                "--VAULT_ROLE_ID_PROBE=" + roleId,
                "--VAULT_SECRET_ID_PROBE=" + secretId,
                "--spring.shell.interactive.enabled=false"));
        args.addAll(List.of(more));
        return new SpringApplicationBuilder(AlpacaProbeApplication.class).run(args.toArray(String[]::new));
    }
}
