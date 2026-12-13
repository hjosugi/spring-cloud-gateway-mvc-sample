package io.github.hjosugi.gateway.proxy;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import io.github.hjosugi.gateway.GatewaySettings;
import io.github.hjosugi.gateway.logging.Exchange;
import io.github.hjosugi.gateway.logging.ExchangeLog;
import io.github.hjosugi.gateway.logging.HeaderLine;
import jakarta.servlet.http.HttpServletRequest;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Sends the request upstream and returns the response, changing nothing that belongs to the message.
 *
 * <p>The gateway's stock proxy handler is not used because it rebuilds parts of the request: it decodes and
 * re-encodes the query string, drops Content-Length and removes X-Forwarded headers. Here the request line
 * target is passed through as received, the header lines go out in the order and spelling they came in, and the
 * body is handed on as the stream the container reads it from. Only the connection-level fields
 * (see {@link HopByHopHeaders}) and {@code Host} are set per hop.
 */
public class TransparentProxyHandler implements HandlerFunction<ServerResponse> {

    private static final Logger log = LoggerFactory.getLogger(TransparentProxyHandler.class);

    private final CloseableHttpClient client;

    private final ExchangeLog exchangeLog;

    private final HttpHost upstream;

    private final String upstreamName;

    private final List<String> hopByHopHeaders;

    public TransparentProxyHandler(CloseableHttpClient client, ExchangeLog exchangeLog, GatewaySettings settings) {
        this.client = client;
        this.exchangeLog = exchangeLog;
        URI uri = settings.upstream().uri();
        this.upstream = new HttpHost(uri.getScheme(), uri.getHost(), uri.getPort());
        this.upstreamName = settings.upstream().name();
        this.hopByHopHeaders = settings.hopByHopHeaders();
    }

    @Override
    public ServerResponse handle(ServerRequest serverRequest) throws IOException {
        HttpServletRequest request = serverRequest.servletRequest();
        Exchange exchange = Exchange.of(request);
        boolean hasContentLength = exchange.hasContentLength();
        boolean chunked = exchange.isChunked();

        BasicClassicHttpRequest outgoing = new BasicClassicHttpRequest(request.getMethod(), upstream, exchange.target());
        byte[] inMemory = exchange.outgoingBody();
        if (inMemory != null) {
            // Same framing as the client used: a length when it sent Content-Length, chunks otherwise.
            outgoing.setEntity(new ByteArrayEntity(inMemory, null, !hasContentLength));
        }
        else if (hasContentLength || chunked) {
            outgoing.setEntity(new InputStreamEntity(exchange.requestBodyStream(),
                    hasContentLength ? request.getContentLengthLong() : -1, null));
        }

        List<HeaderLine> received = exchange.requestHeaders();
        OutgoingRequest layout = new OutgoingRequest(received, hopByHop(received), hasContentLength || chunked);
        HttpClientContext context = HttpClientContext.create();
        context.setAttribute(OutgoingRequest.CONTEXT_ATTRIBUTE, layout);

        ClassicHttpResponse response;
        try {
            response = client.executeOpen(upstream, outgoing, context);
        }
        catch (IOException ex) {
            logRequestPoints(exchange, layout);
            return upstreamFailure(ex, exchange.id(), request.getMethod(), request.getRequestURI());
        }
        exchange.upstreamResponse(response);
        logRequestPoints(exchange, layout);
        return toServerResponse(response, exchange.id(), request.getMethod(), request.getRequestURI());
    }

    /** Points 1 and 2. By now the request body has been read from the client and written upstream. */
    private static void logRequestPoints(Exchange exchange, OutgoingRequest layout) {
        exchange.logClientRequestIfPending();
        exchange.logUpstreamRequest(layout.sent());
    }

    private ServerResponse toServerResponse(ClassicHttpResponse response, String exchangeId, String method,
            String path) {
        Header[] headers = response.getHeaders();
        List<HeaderLine> received = new ArrayList<>(headers.length);
        for (Header header : headers) {
            received.add(new HeaderLine(header.getName(), header.getValue()));
        }
        HopByHopHeaders hopByHop = hopByHop(received);
        List<HeaderLine> forwarded = new ArrayList<>(received.size());
        for (HeaderLine line : received) {
            if (!hopByHop.contains(line.name())) {
                forwarded.add(line);
            }
        }
        if (response.getCode() >= 500) {
            log.atError()
                    .addKeyValue("exchange_id", exchangeId)
                    .addKeyValue("status", response.getCode())
                    .log("{} answered {} to {} {}", upstreamName, response.getCode(), method, path);
        }
        return new UpstreamResponse(response, received, forwarded, exchangeLog, exchangeId);
    }

    private HopByHopHeaders hopByHop(List<HeaderLine> lines) {
        List<String> connectionValues = new ArrayList<>(1);
        for (HeaderLine line : lines) {
            if (line.is(HttpHeaders.CONNECTION)) {
                connectionValues.add(line.value());
            }
        }
        return new HopByHopHeaders(hopByHopHeaders, connectionValues);
    }

    private ServerResponse upstreamFailure(IOException ex, String exchangeId, String method, String path) {
        boolean timeout = ex instanceof SocketTimeoutException || ex instanceof ConnectTimeoutException;
        HttpStatus status = timeout ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        log.atError()
                .addKeyValue("exchange_id", exchangeId)
                .addKeyValue("status", status.value())
                .setCause(ex)
                .log("No response from {} for {} {}", upstreamName, method, path);
        String problem = "{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase() + "\",\"status\":"
                + status.value() + ",\"detail\":\"The upstream service did not return a response\"}";
        return ServerResponse.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem.getBytes(StandardCharsets.UTF_8));
    }
}
