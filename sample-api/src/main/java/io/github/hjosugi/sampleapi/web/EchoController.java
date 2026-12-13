package io.github.hjosugi.sampleapi.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.hjosugi.sampleapi.Digests;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Returns the request as this API received it: request line, header lines and a digest of the body. The body
 * itself is not echoed, so a secret in the request never comes back in a response.
 */
@RestController
public class EchoController {

    public record Echo(String method, String requestUri, String queryString, List<List<String>> headers,
            int bodyLength, String bodySha256) {
    }

    @RequestMapping({ "/api/echo", "/api/echo/**" })
    Echo echo(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readAllBytes();
        List<List<String>> headers = new ArrayList<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            for (String value : Collections.list(request.getHeaders(name))) {
                headers.add(List.of(name, value));
            }
        }
        return new Echo(request.getMethod(), request.getRequestURI(), request.getQueryString(), headers, body.length,
                Digests.sha256Hex(body));
    }
}
