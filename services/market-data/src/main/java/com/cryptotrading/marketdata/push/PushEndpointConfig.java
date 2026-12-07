package com.cryptotrading.marketdata.push;

import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.HttpHandler;
import org.springframework.http.server.reactive.TomcatHttpHandlerAdapter;
import org.springframework.web.server.adapter.WebHttpHandlerBuilder;

/**
 * The browser WebSocket runs on WebFlux's WebSocket API next to the Spring MVC part, on the same Tomcat port: a
 * servlet adapts WebFlux's {@link HttpHandler} at {@value #PATH} (Spring Boot itself starts only one web stack). The
 * upgrade uses Tomcat's standard JSR-356 container. Spring Security's filters run in front of it; {@value #PATH} is
 * anonymous ({@code crypto-trading.security.anonymous-paths}) because the ticket authenticates the connection.
 */
@Configuration(proxyBeanMethods = false)
public class PushEndpointConfig {

    static final String PATH = "/ws";

    @Bean
    ServletRegistrationBean<TomcatHttpHandlerAdapter> pushWebSocketServlet(PushWebSocketHandler handler) {
        HttpHandler httpHandler = WebHttpHandlerBuilder.webHandler(handler).build();
        // The adapter needs a path mapping; "/ws/*" also matches "/ws", other paths are answered with 404.
        ServletRegistrationBean<TomcatHttpHandlerAdapter> registration =
                new ServletRegistrationBean<>(new TomcatHttpHandlerAdapter(httpHandler), PATH + "/*");
        registration.setName("pushWebSocket");
        registration.setAsyncSupported(true);
        registration.setLoadOnStartup(1);
        return registration;
    }
}
