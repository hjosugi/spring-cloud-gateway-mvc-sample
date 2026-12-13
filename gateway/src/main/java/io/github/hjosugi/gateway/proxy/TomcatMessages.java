package io.github.hjosugi.gateway.proxy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import io.github.hjosugi.gateway.logging.HeaderLine;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.http.MimeHeaders;
import org.springframework.http.HttpHeaders;

/**
 * Reads and writes header lines on Tomcat's own header lists, one line at a time and in order.
 *
 * <p>The servlet API cannot do this. It hands out request headers grouped by name, which loses the order of lines
 * with different names and the spelling of every line but the first of a name. On the way out it parses
 * {@code Content-Type} and writes it back in Tomcat's own form ({@code text/plain; charset=utf-8} leaves as
 * {@code text/plain;charset=utf-8}). Tomcat's lists hold the lines as they are, so this valve makes the
 * underlying request and response reachable from the servlet request.
 */
public final class TomcatMessages extends ValveBase {

    private static final String ATTRIBUTE = TomcatMessages.class.getName();

    private record Messages(Request request, Response response) {
    }

    public TomcatMessages() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        request.setAttribute(ATTRIBUTE, new Messages(request, response));
        getNext().invoke(request, response);
    }

    /** The request's header lines in arrival order, each name spelled as it was sent. */
    public static List<HeaderLine> requestHeaders(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof Messages messages) {
            return lines(messages.request().getCoyoteRequest().getMimeHeaders());
        }
        List<HeaderLine> lines = new ArrayList<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            for (String value : Collections.list(request.getHeaders(name))) {
                lines.add(new HeaderLine(name, value));
            }
        }
        return lines;
    }

    /**
     * Sets the status and adds {@code lines} to the response in the given order, values untouched.
     * {@code Content-Length} is also given to Tomcat as a number, because Tomcat frames the body by it.
     */
    static void writeHead(HttpServletRequest request, HttpServletResponse response, int status,
            List<HeaderLine> lines) {
        response.setStatus(status);
        if (!(request.getAttribute(ATTRIBUTE) instanceof Messages messages)) {
            for (HeaderLine line : lines) {
                response.addHeader(line.name(), line.value());
            }
            return;
        }
        org.apache.coyote.Response tomcat = messages.response().getCoyoteResponse();
        MimeHeaders headers = tomcat.getMimeHeaders();
        for (HeaderLine line : lines) {
            headers.addValue(line.name()).setString(line.value());
            if (line.is(HttpHeaders.CONTENT_LENGTH)) {
                try {
                    tomcat.setContentLength(Long.parseLong(line.value().trim()));
                }
                catch (NumberFormatException ex) {
                    // not a number: the line still goes out as it came and the body is sent chunked
                }
            }
        }
    }

    /**
     * The response's header lines. Once the response is committed these are the lines that went out, including
     * the ones Tomcat adds itself (Date when missing, Connection, Transfer-Encoding).
     */
    public static List<HeaderLine> responseHeaders(HttpServletRequest request, HttpServletResponse response) {
        if (request.getAttribute(ATTRIBUTE) instanceof Messages messages) {
            List<HeaderLine> lines = lines(messages.response().getCoyoteResponse().getMimeHeaders());
            if (HeaderLine.first(lines, HttpHeaders.CONTENT_TYPE) == null && response.getContentType() != null) {
                lines.add(new HeaderLine(HttpHeaders.CONTENT_TYPE, response.getContentType()));
            }
            return lines;
        }
        List<HeaderLine> lines = new ArrayList<>();
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : response.getHeaderNames()) {
            if (seen.add(name)) {
                for (String value : response.getHeaders(name)) {
                    lines.add(new HeaderLine(name, value));
                }
            }
        }
        return lines;
    }

    private static List<HeaderLine> lines(MimeHeaders headers) {
        List<HeaderLine> lines = new ArrayList<>(headers.size());
        for (int i = 0; i < headers.size(); i++) {
            lines.add(new HeaderLine(headers.getName(i).toString(), headers.getValue(i).toString()));
        }
        return lines;
    }
}
