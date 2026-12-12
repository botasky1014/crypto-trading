package com.cryptotrading.perf;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Creates the test users in Keycloak before a simulation (admin REST API, idempotent: an existing user keeps its
 * account and only gets the current password). Their accounts are opened by the simulation's first {@code GET
 * /api/me}, like a real first sign-in.
 */
final class PerfUsers {

    private static final Pattern ACCESS_TOKEN = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern REFRESH_TOKEN = Pattern.compile("\"refresh_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern LOGIN_FORM = Pattern.compile("<form[^>]*\\bid=\"kc-form-login\"[^>]*>");
    private static final Pattern ACTION = Pattern.compile("\\baction=\"([^\"]+)\"");
    private static final Pattern CODE = Pattern.compile("[?&]code=([^&]+)");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The client web's redirect URI on the k3d entry point (realm file: https://localhost:8443/*). */
    private static final String REDIRECT_URI = PerfConfig.BASE_URL + "/";

    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");

    private final HttpClient http = HttpClient.newBuilder()
            .sslContext(trustingContext())
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private PerfUsers() {}

    /** Ensures that the users exist and have {@link PerfConfig#USER_PASSWORD}. */
    static void ensure(Iterable<String> usernames) {
        PerfUsers users = new PerfUsers();
        String adminToken = users.adminToken();
        int created = 0;
        int existing = 0;
        for (String username : usernames) {
            if (users.create(adminToken, username)) {
                created++;
            } else {
                users.resetPassword(adminToken, username);
                existing++;
            }
        }
        System.out.printf("Test users: %d created, %d already there%n", created, existing);
    }

    /** Tokens of one test user from the client {@code web}: the access token and the refresh token to renew it. */
    record Tokens(String access, String refresh) {}

    /**
     * Signs the users in through the client {@code web} like the browser does (authorization code with PKCE, the
     * Keycloak login form). The admin-cli password grant is not an option: that client issues admin-API tokens without
     * {@code sub} or roles. The simulations renew the tokens with the refresh token (a public client may).
     */
    static List<Tokens> signIn(Iterable<String> usernames) {
        PerfUsers users = new PerfUsers();
        List<Tokens> tokens = new ArrayList<>();
        for (String username : usernames) {
            tokens.add(users.browserSignIn(username));
        }
        return tokens;
    }

    private Tokens browserSignIn(String username) {
        HttpClient browser = HttpClient.newBuilder()
                .sslContext(trustingContext())
                .cookieHandler(new java.net.CookieManager())
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        String verifier = randomUrlSafe(48);
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier));
        String authorize = PerfConfig.KEYCLOAK_URL + "/realms/" + PerfConfig.REALM + "/protocol/openid-connect/auth?"
                + form(
                        "client_id",
                        "web",
                        "response_type",
                        "code",
                        "scope",
                        "openid",
                        "redirect_uri",
                        REDIRECT_URI,
                        "code_challenge",
                        challenge,
                        "code_challenge_method",
                        "S256",
                        "state",
                        randomUrlSafe(16));
        HttpResponse<String> page = send(
                browser, HttpRequest.newBuilder(URI.create(authorize)).GET().build());
        expect(page, 200, "login page for " + username);
        Matcher form = LOGIN_FORM.matcher(page.body());
        if (!form.find()) {
            throw new IllegalStateException("no login form on Keycloak's page for " + username);
        }
        String action = find(ACTION, form.group(), "login form action").replace("&amp;", "&");
        HttpResponse<String> login = send(
                browser,
                HttpRequest.newBuilder(URI.create(action))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                form("username", username, "password", PerfConfig.USER_PASSWORD, "credentialId", "")))
                        .build());
        String location = login.headers().firstValue("Location").orElse("");
        if (login.statusCode() != 302 || !location.startsWith(REDIRECT_URI)) {
            throw new IllegalStateException("sign-in of " + username + " failed: HTTP " + login.statusCode());
        }
        String code = find(CODE, location, "authorization code");
        HttpResponse<String> token = send(
                browser,
                HttpRequest.newBuilder(URI.create(PerfConfig.TOKEN_URL))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(
                                "grant_type",
                                "authorization_code",
                                "client_id",
                                "web",
                                "code",
                                code,
                                "redirect_uri",
                                REDIRECT_URI,
                                "code_verifier",
                                verifier)))
                        .build());
        expect(token, 200, "token of " + username);
        return new Tokens(
                find(ACCESS_TOKEN, token.body(), "access_token"), find(REFRESH_TOKEN, token.body(), "refresh_token"));
    }

    private static String randomUrlSafe(int bytes) {
        byte[] random = new byte[bytes];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String adminToken() {
        String body = form(
                "grant_type",
                "password",
                "client_id",
                "admin-cli",
                "username",
                PerfConfig.KEYCLOAK_ADMIN_USER,
                "password",
                PerfConfig.KEYCLOAK_ADMIN_PASSWORD);
        HttpResponse<String> response = send(HttpRequest.newBuilder(
                        URI.create(PerfConfig.KEYCLOAK_URL + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build());
        expect(response, 200, "Keycloak admin sign-in");
        return find(ACCESS_TOKEN, response.body(), "access_token");
    }

    /** Returns false if the user already exists. */
    private boolean create(String adminToken, String username) {
        String json = """
                {"username":"%s","email":"%s@perf.invalid","emailVerified":true,"firstName":"Perf","lastName":"%s",
                 "enabled":true,"credentials":[{"type":"password","value":"%s","temporary":false}]}""".formatted(username, username, username, PerfConfig.USER_PASSWORD);
        HttpResponse<String> response = send(adminRequest(adminToken, "/users")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build());
        if (response.statusCode() == 409) {
            return false;
        }
        expect(response, 201, "create user " + username);
        return true;
    }

    private void resetPassword(String adminToken, String username) {
        HttpResponse<String> found = send(adminRequest(
                        adminToken, "/users?exact=true&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8))
                .GET()
                .build());
        expect(found, 200, "find user " + username);
        String id = find(ID, found.body(), "id of " + username);
        String json =
                "{\"type\":\"password\",\"value\":\"%s\",\"temporary\":false}".formatted(PerfConfig.USER_PASSWORD);
        HttpResponse<String> reset = send(adminRequest(adminToken, "/users/" + id + "/reset-password")
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json))
                .build());
        expect(reset, 204, "reset password of " + username);
    }

    private HttpRequest.Builder adminRequest(String adminToken, String path) {
        return HttpRequest.newBuilder(URI.create(PerfConfig.KEYCLOAK_URL + "/admin/realms/" + PerfConfig.REALM + path))
                .header("Authorization", "Bearer " + adminToken);
    }

    private HttpResponse<String> send(HttpRequest request) {
        return send(http, request);
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Keycloak request failed: " + request.uri(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static void expect(HttpResponse<String> response, int status, String what) {
        if (response.statusCode() != status) {
            throw new IllegalStateException(what + ": HTTP " + response.statusCode() + " " + response.body());
        }
    }

    private static String find(Pattern pattern, String body, String what) {
        Matcher matcher = pattern.matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("no " + what + " in Keycloak's answer");
        }
        return matcher.group(1);
    }

    private static String form(String... pairs) {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (!body.isEmpty()) {
                body.append('&');
            }
            body.append(pairs[i]).append('=').append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        return body.toString();
    }

    /**
     * The k3d entry point has a certificate of the cluster's own CA (P9-T06). Like Gatling's own HTTP client, the
     * setup does not check it: the tests only ever talk to the local cluster.
     */
    private static SSLContext trustingContext() {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustAll}, new SecureRandom());
            return context;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
