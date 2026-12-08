package com.cryptotrading.common.audit;

import java.util.Collection;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * {@code actorType} and {@code actorId} of an audit record (design.md 5.9.2), in this order:
 *
 * <ol>
 *   <li>the system actor declared with {@link AuditContext#runAsSystem};
 *   <li>a service client's token (Keycloak service account, e.g. {@code svc-account} calling {@code /internal/**}):
 *       {@code SYSTEM}, {@code system:<client id>} (user decision 2026-12-08);
 *   <li>a user's token: {@code ADMIN} when it has the realm role {@code admin}, otherwise {@code USER}; the id is
 *       the token's {@code sub};
 *   <li>no token (scheduled job, Kafka listener): {@code SYSTEM}, {@code system:<spring.application.name>}.
 * </ol>
 */
record AuditActor(ActorType type, String id) {

    static final String ADMIN_AUTHORITY = "ROLE_ADMIN";
    static final String INTERNAL_SCOPE_PREFIX = "SCOPE_internal.";
    static final String SERVICE_ACCOUNT_PREFIX = "service-account-";

    static AuditActor current(String application) {
        Optional<String> system = AuditContext.systemActor();
        if (system.isPresent()) {
            return new AuditActor(ActorType.SYSTEM, system.get());
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token && token.isAuthenticated()) {
            return fromToken(token);
        }
        return new AuditActor(ActorType.SYSTEM, AuditContext.SYSTEM_PREFIX + application);
    }

    static AuditActor fromToken(JwtAuthenticationToken token) {
        Jwt jwt = token.getToken();
        String client = serviceClient(jwt, token.getAuthorities());
        if (client != null) {
            return new AuditActor(ActorType.SYSTEM, AuditContext.SYSTEM_PREFIX + client);
        }
        String subject = jwt.getSubject();
        String id = subject == null || subject.isBlank() ? "unknown" : subject;
        boolean admin = token.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(ADMIN_AUTHORITY::equals);
        return new AuditActor(admin ? ActorType.ADMIN : ActorType.USER, id);
    }

    /**
     * The client id when the token belongs to a service client: Keycloak puts {@code client_id} into service account
     * tokens and names the account {@code service-account-<client>}; only service clients get {@code internal.*}
     * scopes.
     */
    private static @Nullable String serviceClient(Jwt jwt, Collection<? extends GrantedAuthority> authorities) {
        String clientId = text(jwt.getClaimAsString("client_id"));
        String authorizedParty = text(jwt.getClaimAsString("azp"));
        String username = text(jwt.getClaimAsString("preferred_username"));
        String subject = text(jwt.getSubject());
        boolean serviceAccount = clientId != null
                || (username != null && username.startsWith(SERVICE_ACCOUNT_PREFIX))
                || (subject != null && subject.startsWith("service-account"))
                || authorities.stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(a -> a.startsWith(INTERNAL_SCOPE_PREFIX));
        if (!serviceAccount) {
            return null;
        }
        if (clientId != null) {
            return clientId;
        }
        if (authorizedParty != null) {
            return authorizedParty;
        }
        if (username != null && username.startsWith(SERVICE_ACCOUNT_PREFIX)) {
            return username.substring(SERVICE_ACCOUNT_PREFIX.length());
        }
        return subject == null ? "unknown-client" : subject;
    }

    private static @Nullable String text(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
