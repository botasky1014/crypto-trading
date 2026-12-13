package com.cryptotrading.common.web.tls;

import java.net.Socket;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.KeyManagerFactorySpi;
import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.TrustManagerFactorySpi;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslManagerBundle;

/**
 * Key and trust managers that always use the latest managers of an SSL bundle (P9-T11). Anything built once from
 * them (an {@code SSLContext}, a Netty or gRPC credential) picks up a renewed certificate at its next handshake
 * without being rebuilt.
 *
 * <p>The trust manager checks the peer's chain against the bundle's CA but never the host name: services find each
 * other through Nacos, which hands out Pod IPs that are not in the certificates (user decision, 2026-12-13). Who may
 * call what is still decided by the token scopes.
 */
final class ReloadingManagers {

    private final AtomicReference<X509KeyManager> keyManager = new AtomicReference<>();
    private final AtomicReference<X509TrustManager> trustManager = new AtomicReference<>();

    ReloadingManagers(SslManagerBundle managers) {
        update(managers);
    }

    void update(SslManagerBundle managers) {
        keyManager.set(only(managers.getKeyManagers(), X509KeyManager.class));
        trustManager.set(only(managers.getTrustManagers(), X509TrustManager.class));
    }

    /** The certificate this side presents now (its leaf), for logs. */
    @Nullable
    X509Certificate currentCertificate() {
        X509KeyManager current = keyManager.get();
        String[] aliases = current.getServerAliases("RSA", null);
        if (aliases == null || aliases.length == 0) {
            aliases = current.getServerAliases("EC", null);
        }
        if (aliases == null || aliases.length == 0) {
            return null;
        }
        X509Certificate[] chain = current.getCertificateChain(aliases[0]);
        return chain == null || chain.length == 0 ? null : chain[0];
    }

    SslManagerBundle bundle() {
        return SslManagerBundle.of(new SingleKeyManagerFactory(new Key()), new SingleTrustManagerFactory(new Trust()));
    }

    private static <T> T only(Object[] managers, Class<T> type) {
        return Arrays.stream(managers)
                .filter(type::isInstance)
                .map(type::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("SSL bundle has no " + type.getSimpleName()));
    }

    private final class Key extends X509ExtendedKeyManager {

        @Override
        public String @Nullable [] getClientAliases(String keyType, Principal @Nullable [] issuers) {
            return keyManager.get().getClientAliases(keyType, issuers);
        }

        @Override
        public @Nullable String chooseClientAlias(
                String[] keyType, Principal @Nullable [] issuers, @Nullable Socket socket) {
            return keyManager.get().chooseClientAlias(keyType, issuers, socket);
        }

        @Override
        public String @Nullable [] getServerAliases(String keyType, Principal @Nullable [] issuers) {
            return keyManager.get().getServerAliases(keyType, issuers);
        }

        @Override
        public @Nullable String chooseServerAlias(
                String keyType, Principal @Nullable [] issuers, @Nullable Socket socket) {
            return keyManager.get().chooseServerAlias(keyType, issuers, socket);
        }

        @Override
        public X509Certificate @Nullable [] getCertificateChain(String alias) {
            return keyManager.get().getCertificateChain(alias);
        }

        @Override
        public @Nullable PrivateKey getPrivateKey(String alias) {
            return keyManager.get().getPrivateKey(alias);
        }

        @Override
        public @Nullable String chooseEngineClientAlias(
                String[] keyType, Principal @Nullable [] issuers, @Nullable SSLEngine engine) {
            X509KeyManager current = keyManager.get();
            return current instanceof X509ExtendedKeyManager extended
                    ? extended.chooseEngineClientAlias(keyType, issuers, engine)
                    : current.chooseClientAlias(keyType, issuers, null);
        }

        @Override
        public @Nullable String chooseEngineServerAlias(
                String keyType, Principal @Nullable [] issuers, @Nullable SSLEngine engine) {
            X509KeyManager current = keyManager.get();
            return current instanceof X509ExtendedKeyManager extended
                    ? extended.chooseEngineServerAlias(keyType, issuers, engine)
                    : current.chooseServerAlias(keyType, issuers, null);
        }
    }

    /**
     * Chain checks only. The socket / engine variants are where the JDK does endpoint identification (host name),
     * so they call the plain variants.
     */
    private final class Trust extends X509ExtendedTrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            trustManager.get().checkClientTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            trustManager.get().checkServerTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, @Nullable Socket socket)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, @Nullable Socket socket)
                throws CertificateException {
            checkServerTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, @Nullable SSLEngine engine)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, @Nullable SSLEngine engine)
                throws CertificateException {
            checkServerTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return trustManager.get().getAcceptedIssuers();
        }
    }

    private static final Provider PROVIDER = new Provider("crypto-trading-reloading", "1", "Reloading managers") {};

    /** A factory that hands out one given manager (the JSSE API is factory based). */
    private static final class SingleKeyManagerFactory extends KeyManagerFactory {

        SingleKeyManagerFactory(KeyManager manager) {
            super(
                    new KeyManagerFactorySpi() {
                        @Override
                        protected void engineInit(@Nullable KeyStore keyStore, char @Nullable [] password) {}

                        @Override
                        protected void engineInit(@Nullable ManagerFactoryParameters parameters) {}

                        @Override
                        protected KeyManager[] engineGetKeyManagers() {
                            return new KeyManager[] {manager};
                        }
                    },
                    PROVIDER,
                    "reloading");
        }
    }

    private static final class SingleTrustManagerFactory extends TrustManagerFactory {

        SingleTrustManagerFactory(TrustManager manager) {
            super(
                    new TrustManagerFactorySpi() {
                        @Override
                        protected void engineInit(@Nullable KeyStore keyStore) {}

                        @Override
                        protected void engineInit(@Nullable ManagerFactoryParameters parameters) {}

                        @Override
                        protected TrustManager[] engineGetTrustManagers() {
                            return new TrustManager[] {manager};
                        }
                    },
                    PROVIDER,
                    "reloading");
        }
    }
}
