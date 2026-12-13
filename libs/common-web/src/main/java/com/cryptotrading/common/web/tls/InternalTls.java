package com.cryptotrading.common.web.tls;

import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;

/**
 * This service's certificate for service-to-service mTLS (design.md 8.4, P9-T11). Wraps the configured PEM bundle
 * (Secret {@code <service>-tls} of cert-manager) in {@link ReloadingManagers} and registers that as a second bundle
 * ({@link InternalTlsProperties#dynamicBundle()}), which the gRPC server and client and the gateway's HTTP client
 * name in their properties. {@link #sslContext()} is the same for the internal REST clients.
 *
 * <p>When cert-manager renews the certificate, Spring Boot reloads the PEM bundle (reload-on-update) and this class
 * switches the managers: Tomcat reloads its own connector, everything built from the dynamic bundle uses the new
 * certificate at its next handshake.
 */
public final class InternalTls {

    private static final Logger log = LoggerFactory.getLogger(InternalTls.class);

    private final String bundleName;
    private final ReloadingManagers managers;
    private final SSLContext sslContext;

    InternalTls(SslBundles bundles, SslBundleRegistry registry, String bundleName, String dynamicBundleName) {
        this.bundleName = bundleName;
        SslBundle base = bundles.getBundle(bundleName);
        this.managers = new ReloadingManagers(base.getManagers());
        SslBundle dynamic =
                SslBundle.of(base.getStores(), base.getKey(), base.getOptions(), base.getProtocol(), managers.bundle());
        registry.registerBundle(dynamicBundleName, dynamic);
        this.sslContext = dynamic.createSslContext();
        bundles.addBundleUpdateHandler(bundleName, this::update);
        log.info("mTLS bundle {} loaded: {}", bundleName, describe(managers.currentCertificate()));
    }

    private void update(SslBundle bundle) {
        managers.update(bundle.getManagers());
        log.info("mTLS bundle {} reloaded: {}", bundleName, describe(managers.currentCertificate()));
    }

    /** For clients built on the JDK (internal REST calls): this certificate, the internal CA, no host name check. */
    public SSLContext sslContext() {
        return sslContext;
    }

    private static String describe(@Nullable X509Certificate certificate) {
        return certificate == null
                ? "no certificate"
                : "serial " + certificate.getSerialNumber().toString(16) + ", valid until "
                        + certificate.getNotAfter().toInstant();
    }
}
