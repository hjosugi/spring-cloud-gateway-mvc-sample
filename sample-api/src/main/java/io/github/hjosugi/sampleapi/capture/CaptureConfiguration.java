package io.github.hjosugi.sampleapi.capture;

import io.github.hjosugi.sampleapi.SampleApiSettings;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Request capture exists only to check the gateway. It keeps request lines and headers in memory, which may
 * include credentials, so it is off by default and reading needs the token from {@code sample-api.capture.token}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "sample-api.capture.enabled", havingValue = "true")
public class CaptureConfiguration {

    @Bean
    CaptureStore captureStore(SampleApiSettings settings) {
        return new CaptureStore(settings.capture().maxIds(), settings.capture().maxRequestsPerId());
    }

    @Bean
    CaptureController captureController(CaptureStore store, SampleApiSettings settings) {
        return new CaptureController(store, settings.capture().token());
    }

    @Bean
    FilterRegistrationBean<RequestCaptureFilter> requestCaptureFilter(CaptureStore store) {
        FilterRegistrationBean<RequestCaptureFilter> registration = new FilterRegistrationBean<>(
                new RequestCaptureFilter(store));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
