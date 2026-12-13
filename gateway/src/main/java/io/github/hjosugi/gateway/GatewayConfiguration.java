package io.github.hjosugi.gateway;

import io.github.hjosugi.gateway.additional.RemoveAdditionalField;
import io.github.hjosugi.gateway.logging.ExchangeLog;
import io.github.hjosugi.gateway.logging.ExchangeFilter;
import io.github.hjosugi.gateway.proxy.TomcatMessages;
import io.github.hjosugi.gateway.proxy.TransparentProxyHandler;
import io.github.hjosugi.gateway.wiretap.Wiretap;
import io.github.hjosugi.gateway.wiretap.WiretapHttp11NioProtocol;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.servlet.function.support.RouterFunctionMapping;

@Configuration(proxyBeanMethods = false)
class GatewayConfiguration {

    /**
     * One route: every request goes to the upstream. Only the {@code additional} member is taken out on the way.
     * Error dispatches are left to the gateway itself so that a failure inside the gateway is not proxied.
     */
    @Bean
    RouterFunction<ServerResponse> upstreamRoute(TransparentProxyHandler proxy, RemoveAdditionalField removeAdditional,
            GatewaySettings settings) {
        return GatewayRouterFunctions.route(settings.upstream().name())
                .route(request -> request.servletRequest().getDispatcherType() == DispatcherType.REQUEST, proxy)
                .filter(removeAdditional)
                .build();
    }

    /**
     * Spring MVC answers a CORS preflight request (OPTIONS with Origin and Access-Control-Request-Method) itself,
     * before any handler runs. CORS is the upstream's decision, so this mapping, which is consulted first, hands
     * preflight requests to the route like any other request.
     */
    @Bean
    RouterFunctionMapping passThroughRouterFunctionMapping() {
        RouterFunctionMapping mapping = new RouterFunctionMapping() {
            @Override
            protected HandlerExecutionChain getCorsHandlerExecutionChain(HttpServletRequest request,
                    HandlerExecutionChain chain, CorsConfiguration config) {
                return chain;
            }
        };
        mapping.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return mapping;
    }

    @Bean
    TransparentProxyHandler transparentProxyHandler(CloseableHttpClient upstreamHttpClient, ExchangeLog exchangeLog,
            GatewaySettings settings) {
        return new TransparentProxyHandler(upstreamHttpClient, exchangeLog, settings);
    }

    @Bean
    RemoveAdditionalField removeAdditionalField(GatewaySettings settings) {
        return new RemoveAdditionalField(settings);
    }

    @Bean
    ExchangeLog exchangeLog(GatewaySettings settings) {
        return new ExchangeLog(settings);
    }

    @Bean
    FilterRegistrationBean<ExchangeFilter> exchangeFilter(ExchangeLog exchangeLog) {
        FilterRegistrationBean<ExchangeFilter> registration = new FilterRegistrationBean<>(
                new ExchangeFilter(exchangeLog));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    Wiretap wiretap(GatewaySettings settings) {
        return new Wiretap(settings);
    }

    /**
     * Prepares the service port's Tomcat: access to its header lists for the proxy and, when wiretap is on,
     * tapped client-side sockets. The management port keeps the stock connector.
     */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> gatewayTomcat(Wiretap wiretap) {
        return factory -> {
            factory.addContextValves(new TomcatMessages());
            // Tomcat answers "Expect: 100-continue" as soon as it has the headers. Answer only when the body is
            // actually read, which for a streamed body is when the upstream has asked for it.
            factory.addConnectorCustomizers(connector -> connector.setProperty("continueResponseTiming", "onRead"));
            if (wiretap.enabled()) {
                factory.setProtocol(WiretapHttp11NioProtocol.class.getName());
                factory.addConnectorCustomizers(connector -> {
                    if (connector.getProtocolHandler() instanceof WiretapHttp11NioProtocol protocol) {
                        protocol.wiretap(wiretap);
                    }
                });
            }
        };
    }
}
