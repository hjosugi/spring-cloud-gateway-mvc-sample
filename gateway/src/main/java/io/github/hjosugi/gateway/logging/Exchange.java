package io.github.hjosugi.gateway.logging;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;

/**
 * One request and its response on their way through the gateway.
 *
 * <p>It holds the request body in whichever form the route needs and no other: read into memory once when a
 * member has to be taken out of it, otherwise as the container's stream, which the proxy hands to the upstream
 * connection as it is.
 */
public final class Exchange {

    private static final String ATTRIBUTE = Exchange.class.getName();

    private static final byte[] NO_BODY = new byte[0];

    private final String id;

    private final HttpServletRequest request;

    private final List<HeaderLine> requestHeaders;

    private final ExchangeLog log;

    private boolean clientRequestLogged;

    private byte[] outgoingBody;

    private BoundedCapture streamed;

    private Closeable upstreamResponse;

    public Exchange(String id, HttpServletRequest request, List<HeaderLine> requestHeaders, ExchangeLog log) {
        this.id = id;
        this.request = request;
        this.requestHeaders = requestHeaders;
        this.log = log;
        request.setAttribute(ATTRIBUTE, this);
    }

    public static Exchange of(HttpServletRequest request) {
        return (Exchange) request.getAttribute(ATTRIBUTE);
    }

    public String id() {
        return id;
    }

    /** Header lines of the client's request, in arrival order and spelled as received. */
    public List<HeaderLine> requestHeaders() {
        return requestHeaders;
    }

    public boolean hasContentLength() {
        return request.getHeader(HttpHeaders.CONTENT_LENGTH) != null;
    }

    public boolean isChunked() {
        return request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null;
    }

    /** Path and query exactly as received; the servlet container does not decode either. */
    public String target() {
        String query = request.getQueryString();
        return query == null ? request.getRequestURI() : request.getRequestURI() + '?' + query;
    }

    /**
     * Reads the whole request body into memory, at most {@code maxBytes} of it.
     *
     * @return the body, or {@code null} when it is longer than {@code maxBytes}
     */
    public byte[] readRequestBody(long maxBytes) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            return null;
        }
        InputStream in = request.getInputStream();
        byte[] body;
        if (declared >= 0) {
            body = in.readNBytes((int) declared); // one array of the exact size
        }
        else {
            ByteArrayOutputStream collected = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (collected.size() + read > maxBytes) {
                    return null;
                }
                collected.write(buffer, 0, read);
            }
            body = collected.toByteArray();
        }
        this.outgoingBody = body;
        logClientRequest(body, body.length);
        return body;
    }

    /** The body to send upstream when it differs from what was received. */
    public void outgoingBody(byte[] body) {
        this.outgoingBody = body;
    }

    /** The in-memory body to send upstream, or {@code null} when the body is streamed. */
    public byte[] outgoingBody() {
        return outgoingBody;
    }

    /**
     * The request body as the container delivers it. The bytes pass through unchanged; their beginning is noted
     * for the log on the way.
     */
    public InputStream requestBodyStream() throws IOException {
        this.streamed = new BoundedCapture(log.maxBodyBytes());
        return new FilterInputStream(request.getInputStream()) {
            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b >= 0) {
                    streamed.write(b);
                }
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                if (read > 0) {
                    streamed.write(buffer, offset, read);
                }
                return read;
            }
        };
    }

    /** Logs point 1 unless it already was. Called once the request body has been read as far as it will be. */
    public void logClientRequestIfPending() {
        if (clientRequestLogged) {
            return;
        }
        if (streamed != null) {
            logClientRequest(streamed.bytes(), streamed.total());
        }
        else {
            logClientRequest(NO_BODY, 0);
        }
    }

    /** Logs point 2 with the header lines that went on the wire. */
    public void logUpstreamRequest(List<HeaderLine> sentHeaders) {
        if (outgoingBody != null) {
            log.request(Hop.GATEWAY_TO_UPSTREAM, id, request.getMethod(), target(), sentHeaders, outgoingBody,
                    outgoingBody.length);
        }
        else if (streamed != null) {
            log.request(Hop.GATEWAY_TO_UPSTREAM, id, request.getMethod(), target(), sentHeaders, streamed.bytes(),
                    streamed.total());
        }
        else {
            log.request(Hop.GATEWAY_TO_UPSTREAM, id, request.getMethod(), target(), sentHeaders, NO_BODY, 0);
        }
    }

    /** Registers the upstream response so that it is closed even if nobody writes it to the client. */
    public void upstreamResponse(Closeable response) {
        this.upstreamResponse = response;
    }

    public void close() {
        if (upstreamResponse != null) {
            try {
                upstreamResponse.close();
            }
            catch (IOException ex) {
                // already closed or the connection is gone
            }
            upstreamResponse = null;
        }
        outgoingBody = null;
    }

    private void logClientRequest(byte[] body, long bodyBytes) {
        clientRequestLogged = true;
        log.request(Hop.CLIENT_TO_GATEWAY, id, request.getMethod(), target(), requestHeaders, body, bodyBytes);
    }
}
