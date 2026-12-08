package com.cryptotrading.common.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class AuditActorTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void userAndAdminComeFromTheToken() {
        signIn(jwt -> jwt.subject("u-1").claim("azp", "web"), List.of("ROLE_USER"));
        assertThat(AuditActor.current("order")).isEqualTo(new AuditActor(ActorType.USER, "u-1"));

        signIn(jwt -> jwt.subject("a-1").claim("azp", "web"), List.of("ROLE_USER", "ROLE_ADMIN"));
        assertThat(AuditActor.current("order")).isEqualTo(new AuditActor(ActorType.ADMIN, "a-1"));
    }

    @Test
    void serviceClientIsASystemActor() {
        signIn(
                jwt -> jwt.subject("0c1d").claim("client_id", "svc-account").claim("azp", "svc-account"),
                List.of("SCOPE_internal.ledger"));
        assertThat(AuditActor.current("ledger")).isEqualTo(new AuditActor(ActorType.SYSTEM, "system:svc-account"));

        signIn(jwt -> jwt.subject("0c1e").claim("preferred_username", "service-account-svc-order"), List.of());
        assertThat(AuditActor.current("ledger")).isEqualTo(new AuditActor(ActorType.SYSTEM, "system:svc-order"));

        signIn(jwt -> jwt.subject("0c1f").claim("azp", "svc-strategy"), List.of("SCOPE_internal.order"));
        assertThat(AuditActor.current("order")).isEqualTo(new AuditActor(ActorType.SYSTEM, "system:svc-strategy"));
    }

    @Test
    void declaredSystemActorWinsOverTheToken() {
        signIn(jwt -> jwt.subject("u-1"), List.of());
        AuditContext.runAsSystem(
                "system:account-reset",
                () -> assertThat(AuditActor.current("account"))
                        .isEqualTo(new AuditActor(ActorType.SYSTEM, "system:account-reset")));
    }

    @Test
    void withoutTokenTheApplicationIsTheActor() {
        assertThat(AuditActor.current("ledger")).isEqualTo(new AuditActor(ActorType.SYSTEM, "system:ledger"));
    }

    @Test
    void contextValidatesAndNests() {
        assertThatThrownBy(() -> AuditContext.runAsSystem("reconcile", () -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AuditContext.runOnBehalfOf(" ", () -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        String inner = AuditContext.callOnBehalfOf(
                "u-1",
                () -> AuditContext.callOnBehalfOf(
                        "u-2", () -> AuditContext.onBehalfOf().orElseThrow()));
        assertThat(inner).isEqualTo("u-2");
        assertThat(AuditContext.onBehalfOf()).isEmpty();
        assertThat(AuditContext.systemActor()).isEmpty();
    }

    private static void signIn(Consumer<Jwt.Builder> claims, List<String> authorities) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "none")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60));
        claims.accept(builder);
        List<GrantedAuthority> granted = authorities.stream()
                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                .toList();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(builder.build(), granted));
    }
}
