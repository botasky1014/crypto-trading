package com.cryptotrading.common.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.x509;

import com.cryptotrading.common.web.tls.InternalTls;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * With mTLS switched on (P9-T11), {@code /internal/**} needs a client certificate besides the service scope; the
 * rest of the API is unchanged. Tomcat verifies the certificate against the internal CA before the request gets
 * here; MockMvc only sets the request attribute it would set.
 */
@SpringBootTest(
        properties = {
            "spring.application.name=sample",
            "crypto-trading.tls.bundle=internal",
            "spring.ssl.bundle.pem.internal.keystore.certificate=classpath:tls/first.crt",
            "spring.ssl.bundle.pem.internal.keystore.private-key=classpath:tls/first.key",
            "spring.ssl.bundle.pem.internal.truststore.certificate=classpath:tls/ca.crt"
        })
@AutoConfigureMockMvc
@Import(SecurityRulesTest.FakeKeycloak.class)
class InternalClientCertificateTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    SslBundles sslBundles;

    @Autowired
    InternalTls internalTls;

    @Test
    void internalApiNeedsAClientCertificateAsWell() throws Exception {
        assertThat(mvc.get()
                        .uri("/internal/ping")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + SecurityRulesTest.SERVICE_TOKEN)
                        .exchange())
                .hasStatus(403);

        assertThat(mvc.get()
                        .uri("/internal/ping")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + SecurityRulesTest.SERVICE_TOKEN)
                        .with(x509("tls/first.crt"))
                        .exchange())
                .hasStatusOk();
    }

    @Test
    void aCertificateDoesNotReplaceTheScope() throws Exception {
        assertThat(mvc.get()
                        .uri("/internal/ping")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + SecurityRulesTest.OTHER_SERVICE_TOKEN)
                        .with(x509("tls/first.crt"))
                        .exchange())
                .hasStatus(403);
        assertThat(mvc.get().uri("/internal/ping").with(x509("tls/first.crt")).exchange())
                .hasStatus(401);
    }

    @Test
    void theRestOfTheApiNeedsNoCertificate() {
        assertThat(mvc.get()
                        .uri("/sample/quote")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + SecurityRulesTest.USER_TOKEN)
                        .exchange())
                .hasStatusOk();
    }

    @Test
    void registersTheDynamicBundle() {
        assertThat(sslBundles.getBundleNames()).contains("internal", "internal-dynamic");
        assertThat(internalTls.sslContext()).isNotNull();
    }
}
