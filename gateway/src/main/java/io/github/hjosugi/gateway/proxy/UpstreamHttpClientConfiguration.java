package io.github.hjosugi.gateway.proxy;

import io.github.hjosugi.gateway.GatewaySettings;
import io.github.hjosugi.gateway.wiretap.Wiretap;
import io.github.hjosugi.gateway.wiretap.WiretapSocket;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.DetachedSocketFactory;
import org.apache.hc.client5.http.io.HttpClientConnectionOperator;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The HTTP client for the hop from the gateway to the upstream. Everything a general-purpose client does on its
 * own initiative is switched off, because each of those features changes the request or the response:
 * default User-Agent, Accept-Encoding and transparent decompression, cookies, redirects, retries and
 * protocol upgrade.
 */
@Configuration(proxyBeanMethods = false)
class UpstreamHttpClientConfiguration {

    @Bean(destroyMethod = "close")
    CloseableHttpClient upstreamHttpClient(GatewaySettings settings, Wiretap wiretap) {
        GatewaySettings.Upstream upstream = settings.upstream();
        Timeout connectTimeout = Timeout.ofMilliseconds(upstream.connectTimeout().toMillis());
        Timeout responseTimeout = Timeout.ofMilliseconds(upstream.responseTimeout().toMillis());

        PoolingHttpClientConnectionManager connections = connectionManagerBuilder(wiretap)
                .setMaxConnTotal(upstream.maxConnections())
                .setMaxConnPerRoute(upstream.maxConnections())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(connectTimeout)
                        .setSocketTimeout(responseTimeout)
                        // the upstream closes idle connections; check an idle one before reusing it
                        .setValidateAfterInactivity(TimeValue.ofMilliseconds(upstream.validateAfterInactivity().toMillis()))
                        .setTimeToLive(TimeValue.ofMilliseconds(upstream.timeToLive().toMillis()))
                        .build())
                .build();

        return HttpClientBuilder.create()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(connectTimeout)
                        .setResponseTimeout(responseTimeout)
                        .setProtocolUpgradeEnabled(false)
                        .setExpectContinueEnabled(false)
                        .build())
                .disableDefaultUserAgent()
                .disableContentCompression()
                .disableCookieManagement()
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableAuthCaching()
                .disableConnectionState()
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofMilliseconds(upstream.idleTimeout().toMillis()))
                // Last, after the client has computed Host, the body framing and Connection for this hop.
                .addRequestInterceptorLast((request, entity, context) -> {
                    if (context.getAttribute(OutgoingRequest.CONTEXT_ATTRIBUTE) instanceof OutgoingRequest outgoing) {
                        outgoing.layOut(request);
                    }
                })
                .build();
    }

    private static PoolingHttpClientConnectionManagerBuilder connectionManagerBuilder(Wiretap wiretap) {
        if (!wiretap.enabled()) {
            return PoolingHttpClientConnectionManagerBuilder.create();
        }
        DetachedSocketFactory tappedSockets = socksProxy -> new WiretapSocket(wiretap);
        return new PoolingHttpClientConnectionManagerBuilder() {
            @Override
            protected HttpClientConnectionOperator createConnectionOperator(SchemePortResolver schemePortResolver,
                    DnsResolver dnsResolver, TlsSocketStrategy tlsSocketStrategy) {
                return new DefaultHttpClientConnectionOperator(tappedSockets, schemePortResolver, dnsResolver,
                        RegistryBuilder.<TlsSocketStrategy>create().register("https", tlsSocketStrategy).build());
            }
        };
    }
}
