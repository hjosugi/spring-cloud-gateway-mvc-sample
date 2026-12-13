package io.github.hjosugi.gateway.logging;

import java.io.IOException;
import java.util.UUID;

import io.github.hjosugi.gateway.proxy.TomcatMessages;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Opens an {@link Exchange} for each request and logs the two client-side points: the request as the client sent
 * it (point 1) and the response as the gateway returned it (point 4).
 *
 * <p>The filter does not read or wrap the request. A request without a body is logged at once; one with a body is
 * logged when the body has been read by whoever needs it.
 */
public class ExchangeFilter extends OncePerRequestFilter {

    private final ExchangeLog exchangeLog;

    public ExchangeFilter(ExchangeLog exchangeLog) {
        this.exchangeLog = exchangeLog;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Exchange exchange = new Exchange(UUID.randomUUID().toString(), request,
                TomcatMessages.requestHeaders(request), exchangeLog);
        if (!exchange.hasContentLength() && !exchange.isChunked()) {
            exchange.logClientRequestIfPending();
        }
        CapturingResponse capturing = new CapturingResponse(response, exchangeLog.maxBodyBytes());
        try {
            chain.doFilter(request, capturing);
        }
        finally {
            exchange.logClientRequestIfPending();
            exchange.close();
            BoundedCapture sent = capturing.capture();
            exchangeLog.response(Hop.GATEWAY_TO_CLIENT, exchange.id(), response.getStatus(),
                    TomcatMessages.responseHeaders(request, response), sent.bytes(), sent.total());
        }
    }
}
