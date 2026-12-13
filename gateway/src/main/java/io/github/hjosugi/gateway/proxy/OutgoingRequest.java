package io.github.hjosugi.gateway.proxy;

import java.util.ArrayList;
import java.util.List;

import io.github.hjosugi.gateway.logging.HeaderLine;

import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.message.BasicHeader;

/**
 * Lays out the header lines of the request to the upstream.
 *
 * <p>The client's lines go out in the order and spelling they arrived in. Three of them describe this hop and get
 * this hop's value in their original place: {@code Host} names the upstream, and {@code Content-Length} or
 * {@code Transfer-Encoding} describe the body that is actually sent. Connection-level lines of the client are
 * left out, and the ones the HTTP client adds for its own connection come last.
 */
final class OutgoingRequest {

    static final String CONTEXT_ATTRIBUTE = OutgoingRequest.class.getName();

    private final List<HeaderLine> received;

    private final HopByHopHeaders hopByHop;

    private final boolean bodyFraming;

    private List<HeaderLine> sent = List.of();

    /**
     * @param received the client's header lines in arrival order
     * @param bodyFraming the client sent Content-Length or Transfer-Encoding
     */
    OutgoingRequest(List<HeaderLine> received, HopByHopHeaders hopByHop, boolean bodyFraming) {
        this.received = received;
        this.hopByHop = hopByHop;
        this.bodyFraming = bodyFraming;
    }

    /** The header lines that went on the wire, once {@link #layOut} has run. */
    List<HeaderLine> sent() {
        return sent;
    }

    /**
     * Replaces the headers of {@code request}. At this point it carries only what the HTTP client computed for
     * this hop.
     */
    void layOut(HttpRequest request) {
        String host = value(request, HttpHeaders.HOST);
        // The client adds "Content-Length: 0" to a bodiless POST, PUT or PATCH. If the original had no such
        // line, neither does the forwarded request.
        String contentLength = bodyFraming ? value(request, HttpHeaders.CONTENT_LENGTH) : null;
        String transferEncoding = value(request, HttpHeaders.TRANSFER_ENCODING);

        List<HeaderLine> lines = new ArrayList<>(received.size() + 2);
        for (HeaderLine line : received) {
            if (line.is(HttpHeaders.HOST)) {
                if (host != null) {
                    lines.add(new HeaderLine(line.name(), host));
                    host = null;
                }
            }
            else if (line.is(HttpHeaders.CONTENT_LENGTH)) {
                if (contentLength != null) {
                    lines.add(new HeaderLine(line.name(), contentLength));
                    contentLength = null;
                }
            }
            else if (line.is(HttpHeaders.TRANSFER_ENCODING)) {
                if (transferEncoding != null) {
                    lines.add(new HeaderLine(line.name(), transferEncoding));
                    transferEncoding = null;
                }
            }
            else if (!hopByHop.contains(line.name())) {
                lines.add(line);
            }
        }
        if (host != null) {
            lines.add(new HeaderLine(HttpHeaders.HOST, host));
        }
        if (contentLength != null) {
            lines.add(new HeaderLine(HttpHeaders.CONTENT_LENGTH, contentLength));
        }
        if (transferEncoding != null) {
            lines.add(new HeaderLine(HttpHeaders.TRANSFER_ENCODING, transferEncoding));
        }
        boolean awaitsContinue = "100-continue".equalsIgnoreCase(HeaderLine.first(received, HttpHeaders.EXPECT));
        for (Header header : request.getHeaders()) {
            String name = header.getName();
            if (name.equalsIgnoreCase(HttpHeaders.HOST) || name.equalsIgnoreCase(HttpHeaders.CONTENT_LENGTH)
                    || name.equalsIgnoreCase(HttpHeaders.TRANSFER_ENCODING)) {
                continue;
            }
            if (awaitsContinue && name.equalsIgnoreCase(HttpHeaders.CONNECTION)) {
                // When the upstream refuses the expectation, the HTTP client would still send a short body to
                // keep the connection usable, and to do that it would ask the client for the body. A connection
                // that is closed afterwards needs no such repair.
                lines.add(new HeaderLine(name, "close"));
                continue;
            }
            lines.add(new HeaderLine(name, header.getValue()));
        }

        Header[] headers = new Header[lines.size()];
        for (int i = 0; i < headers.length; i++) {
            headers[i] = new BasicHeader(lines.get(i).name(), lines.get(i).value());
        }
        request.setHeaders(headers);
        this.sent = lines;
    }

    private static String value(HttpRequest request, String name) {
        Header header = request.getFirstHeader(name);
        return header == null ? null : header.getValue();
    }
}
