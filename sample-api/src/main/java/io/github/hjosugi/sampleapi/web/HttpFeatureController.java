package io.github.hjosugi.sampleapi.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Responses that a careless proxy tends to change: binary and compressed bodies, redirects, repeated headers,
 * chunked transfer, conditional requests and error statuses.
 */
@RestController
@RequestMapping("/api/http")
public class HttpFeatureController {

    private static final String BINARY_ETAG = "\"binary-v1\"";

    private static final byte[] BINARY = binary();

    private static final byte[] GZIPPED = gzip("{\"compressed\":true,\"text\":\"圧縮されたままクライアントへ届く\"}");

    @GetMapping("/binary")
    ResponseEntity<byte[]> binary(@RequestHeader(name = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        if (BINARY_ETAG.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(BINARY_ETAG).build();
        }
        return ResponseEntity.ok().eTag(BINARY_ETAG).contentType(MediaType.APPLICATION_OCTET_STREAM).body(BINARY);
    }

    @GetMapping("/gzip")
    ResponseEntity<byte[]> gzip() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                .header(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING)
                .contentType(MediaType.APPLICATION_JSON)
                .body(GZIPPED);
    }

    @GetMapping("/redirect")
    ResponseEntity<Void> redirect() {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/api/users/alice")).build();
    }

    @GetMapping("/cookies")
    ResponseEntity<String> cookies() {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, "session=abc123; Path=/; HttpOnly")
                .header(HttpHeaders.SET_COOKIE, "theme=dark; Path=/; Max-Age=3600")
                .contentType(MediaType.TEXT_PLAIN)
                .body("two cookies");
    }

    @GetMapping("/headers")
    ResponseEntity<String> headers() {
        return ResponseEntity.ok()
                .header("X-Multi", "first")
                .header("X-Multi", "second")
                .header("X-Mixed-Case-Name", "Value With Spaces")
                .header(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0")
                .header(HttpHeaders.CONTENT_LANGUAGE, "ja")
                .contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"))
                .body("ヘッダーの確認");
    }

    @GetMapping("/chunked")
    void chunked(@RequestParam(defaultValue = "3") int parts, HttpServletResponse response) throws IOException {
        response.setContentType(MediaType.TEXT_PLAIN_VALUE);
        OutputStream out = response.getOutputStream();
        for (int i = 1; i <= parts; i++) {
            out.write(("part-" + i + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    @GetMapping("/large")
    ResponseEntity<byte[]> large(@RequestParam(defaultValue = "200000") int bytes) {
        byte[] body = new byte[Math.max(0, Math.min(bytes, 5_000_000))];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) ('a' + (i % 26));
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(body);
    }

    @GetMapping("/status/{code}")
    ResponseEntity<ApiError> status(@PathVariable int code) {
        if (code < 200 || code > 599) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_status", "status must be between 200 and 599");
        }
        return ResponseEntity.status(code).body(new ApiError("status_" + code, "Requested status " + code));
    }

    @GetMapping("/fail")
    void fail() {
        throw new IllegalStateException("Deliberate failure for the error log route");
    }

    private static byte[] binary() {
        byte[] bytes = new byte[1024];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        return bytes;
    }

    private static byte[] gzip(String text) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(buffer)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return buffer.toByteArray();
    }
}
