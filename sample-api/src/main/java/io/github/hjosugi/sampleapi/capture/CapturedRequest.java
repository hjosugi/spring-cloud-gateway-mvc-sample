package io.github.hjosugi.sampleapi.capture;

import java.util.List;

/**
 * One request as this API received it: request line, header lines in arrival order, and the length and SHA-256
 * of the body. The body bytes are not kept; the digest is enough to tell whether two bodies are the same.
 */
public record CapturedRequest(String method, String requestUri, String queryString, String protocol,
        List<List<String>> headers, int bodyLength, String bodySha256) {
}
