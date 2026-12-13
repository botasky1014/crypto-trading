package com.cryptotrading.common.web.tls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;

/** Handshakes with the dynamic bundle (P9-T11): internal CA only, no host name check, renewed certificates. */
class InternalTlsTest {

    private static SslBundle pem(String name, String trust) {
        return SslBundle.of(new PemSslStoreBundle(
                PemSslStoreDetails.forCertificate("classpath:tls/" + name + ".crt")
                        .withPrivateKey("classpath:tls/" + name + ".key"),
                PemSslStoreDetails.forCertificate("classpath:tls/" + trust + ".crt")));
    }

    private static InternalTls tls(DefaultSslBundleRegistry registry, String name, String trust) {
        registry.registerBundle("internal", pem(name, trust));
        return new InternalTls(registry, registry, "internal", "internal-dynamic");
    }

    /** One handshake with a server that wants a client certificate; returns the server's certificate serial. */
    private static BigInteger handshake(SSLContext server, SSLContext client, boolean expectClientCertificate)
            throws Exception {
        try (SSLServerSocket listener = (SSLServerSocket)
                server.getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            listener.setWantClientAuth(true);
            CompletableFuture<Boolean> sawClientCertificate = CompletableFuture.supplyAsync(() -> {
                try (SSLSocket accepted = (SSLSocket) listener.accept()) {
                    InputStream in = accepted.getInputStream();
                    int read = in.read();
                    boolean present;
                    try {
                        present = accepted.getSession().getPeerCertificates().length > 0;
                    } catch (javax.net.ssl.SSLPeerUnverifiedException e) {
                        present = false;
                    }
                    accepted.getOutputStream().write(read);
                    return present;
                } catch (IOException e) {
                    return false;
                }
            });
            try (SSLSocket socket = (SSLSocket)
                    client.getSocketFactory().createSocket(InetAddress.getLoopbackAddress(), listener.getLocalPort())) {
                // Like a client that calls a Pod IP: the name matches nothing in the certificate.
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                parameters.setServerNames(List.of(new SNIHostName("10-42-0-7.unrelated.name")));
                socket.setSSLParameters(parameters);
                OutputStream out = socket.getOutputStream();
                out.write(1);
                out.flush();
                assertThat(socket.getInputStream().read()).isEqualTo(1);
                assertThat(sawClientCertificate.get(5, TimeUnit.SECONDS)).isEqualTo(expectClientCertificate);
                return ((X509Certificate) socket.getSession().getPeerCertificates()[0]).getSerialNumber();
            }
        }
    }

    @Test
    void trustsTheInternalCaWithoutCheckingTheHostName() throws Exception {
        InternalTls server = tls(new DefaultSslBundleRegistry(), "first", "ca");
        InternalTls client = tls(new DefaultSslBundleRegistry(), "second", "ca");

        BigInteger serial = handshake(server.sslContext(), client.sslContext(), true);

        assertThat(serial).isEqualTo(certificate("first").getSerialNumber());
    }

    @Test
    void rejectsACertificateOfAnotherCa() {
        InternalTls server = tls(new DefaultSslBundleRegistry(), "foreign", "foreign");
        InternalTls client = tls(new DefaultSslBundleRegistry(), "second", "ca");

        assertThatThrownBy(() -> handshake(server.sslContext(), client.sslContext(), true))
                .hasMessageContaining("PKIX path building failed")
                .isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    void usesTheRenewedCertificateWithoutRebuildingTheContext() throws Exception {
        DefaultSslBundleRegistry registry = new DefaultSslBundleRegistry();
        InternalTls server = tls(registry, "first", "ca");
        InternalTls client = tls(new DefaultSslBundleRegistry(), "second", "ca");
        SSLContext built = server.sslContext();

        // What reload-on-update does when cert-manager writes a new certificate into the Secret.
        registry.updateBundle("internal", pem("second", "ca"));

        assertThat(server.sslContext()).isSameAs(built);
        assertThat(handshake(built, client.sslContext(), true))
                .isEqualTo(certificate("second").getSerialNumber());
        assertThat(registry.getBundle("internal-dynamic")).isNotNull();
    }

    private static X509Certificate certificate(String name) throws Exception {
        try (InputStream in = InternalTlsTest.class.getResourceAsStream("/tls/" + name + ".crt")) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }
}
