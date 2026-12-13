package io.github.hjosugi.gateway.proxy;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

import io.github.hjosugi.gateway.logging.BoundedCapture;
import io.github.hjosugi.gateway.logging.ExchangeLog;
import io.github.hjosugi.gateway.logging.HeaderLine;
import io.github.hjosugi.gateway.logging.Hop;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The upstream's response on its way to the client: status, header lines and body stream, written out as they
 * came.
 *
 * <p>It implements {@link ServerResponse} itself. The framework's own implementations collect headers in a map
 * and, for GET and HEAD, compare ETag and Last-Modified with the request's conditions; when those match they
 * answer 304 and skip the body. Whether a response is 200 or 304 is the upstream's decision, so none of that
 * runs here.
 */
final class UpstreamResponse implements ServerResponse {

    private final ClassicHttpResponse response;

    private final List<HeaderLine> received;

    private final List<HeaderLine> forwarded;

    private final ExchangeLog exchangeLog;

    private final String exchangeId;

    /**
     * @param received every header line of the upstream response, in arrival order
     * @param forwarded the lines that go to the client: {@code received} without the connection-level ones
     */
    UpstreamResponse(ClassicHttpResponse response, List<HeaderLine> received, List<HeaderLine> forwarded,
            ExchangeLog exchangeLog, String exchangeId) {
        this.response = response;
        this.received = received;
        this.forwarded = forwarded;
        this.exchangeLog = exchangeLog;
        this.exchangeId = exchangeId;
    }

    @Override
    public HttpStatusCode statusCode() {
        return HttpStatusCode.valueOf(response.getCode());
    }

    /** A view for route filters that inspect the response. The client is sent {@code forwarded}, not this map. */
    @Override
    public HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        for (HeaderLine line : forwarded) {
            headers.add(line.name(), line.value());
        }
        return HttpHeaders.readOnlyHttpHeaders(headers);
    }

    @Override
    public MultiValueMap<String, Cookie> cookies() {
        return new LinkedMultiValueMap<>();
    }

    @Override
    public ModelAndView writeTo(HttpServletRequest servletRequest, HttpServletResponse servletResponse,
            Context context) throws IOException {
        HttpEntity entity = response.getEntity();
        try (response; LoggedBody body = new LoggedBody(entity == null ? InputStream.nullInputStream() : entity.getContent())) {
            TomcatMessages.writeHead(servletRequest, servletResponse, response.getCode(), forwarded);
            copy(body, servletResponse.getOutputStream());
        }
        return null;
    }

    /**
     * Passes bytes on as they arrive. The flush after the last byte commits the response before the container
     * could decide to add a Content-Length of its own, so a response that came chunked leaves chunked.
     */
    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (in.available() == 0) {
                out.flush();
            }
        }
        out.flush();
    }

    /** The response body from upstream. Logs point 3 once, when the body has been read or given up. */
    private final class LoggedBody extends FilterInputStream {

        private final BoundedCapture capture = new BoundedCapture(exchangeLog.maxBodyBytes());

        private boolean logged;

        LoggedBody(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b < 0) {
                logOnce();
            }
            else {
                capture.write(b);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read < 0) {
                logOnce();
            }
            else {
                capture.write(buffer, offset, read);
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            logOnce();
            super.close();
        }

        private void logOnce() {
            if (!logged) {
                logged = true;
                exchangeLog.response(Hop.UPSTREAM_TO_GATEWAY, exchangeId, response.getCode(), received,
                        capture.bytes(), capture.total());
            }
        }
    }
}
