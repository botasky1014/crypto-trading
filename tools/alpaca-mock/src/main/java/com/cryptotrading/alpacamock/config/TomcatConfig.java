package com.cryptotrading.alpacamock.config;

import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Configuration;

/**
 * Tomcat setup: a second connector for the WebSocket port ({@code mock.websocket-port}, 8098), and encoded
 * slashes passed through so that {@code GET /v2/assets/BTC%2FUSD} reaches the controller as one segment.
 */
@Configuration
public class TomcatConfig implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

    private final MockProperties properties;

    public TomcatConfig(MockProperties properties) {
        this.properties = properties;
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addConnectorCustomizers(TomcatConfig::passEncodedSlashes);
        int port = properties.getWebsocketPort();
        if (port >= 0) {
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(port);
            passEncodedSlashes(connector);
            factory.addAdditionalConnectors(connector);
        }
    }

    private static void passEncodedSlashes(Connector connector) {
        connector.setEncodedSolidusHandling(EncodedSolidusHandling.PASS_THROUGH.getValue());
    }
}
