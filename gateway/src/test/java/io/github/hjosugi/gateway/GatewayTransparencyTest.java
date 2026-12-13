package io.github.hjosugi.gateway;

import static io.github.hjosugi.gateway.support.GatewayTestSupport.request;
import static io.github.hjosugi.gateway.support.RawHttp.bytes;
import static io.github.hjosugi.gateway.support.StubUpstream.response;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import io.github.hjosugi.gateway.support.RawHttp;
import io.github.hjosugi.gateway.support.StubUpstream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Old against new: each case is sent once straight to the upstream (the client before the gateway existed) and
 * once through the gateway (the client after), over raw sockets. The upstream must receive the same request both
 * times and the client must receive the same response both times.
 *
 * <p>The new client adds {@code additional} to its JSON bodies. That member is the one intended difference: it is
 * present on the way into the gateway and must be gone on the way out.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayTransparencyTest {

    private static final StubUpstream upstream = new StubUpstream();

    private static final String ADDITIONAL = "aB3dE5fG7h";

    @LocalServerPort
    private int gatewayPort;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("gateway.upstream.uri", () -> "http://127.0.0.1:" + upstream.port());
        registry.add("management.server.port", () -> "0");
    }

    @BeforeEach
    void reset() {
        upstream.clear();
        upstream.respondWith(request -> response("200", "Content-Type: application/json\r\n", bytes("{\"ok\":true}")));
    }

    /**
     * @param oldBody what the client sent before the gateway existed
     * @param newBody what it sends now; differs from {@code oldBody} only by the {@code additional} member
     */
    record RequestCase(String name, String requestLine, String headerLines, byte[] oldBody, byte[] newBody,
            boolean chunked) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static RequestCase json(String name, String oldBody, String newBody) {
        return new RequestCase(name, "POST /api/login HTTP/1.1", "Content-Type: application/json\r\n", bytes(oldBody),
                bytes(newBody), false);
    }

    private static RequestCase same(String name, String requestLine, String headerLines, byte[] body) {
        return new RequestCase(name, requestLine, headerLines, body, body, false);
    }

    static Stream<RequestCase> requests() {
        byte[] everyByte = new byte[256];
        for (int i = 0; i < everyByte.length; i++) {
            everyByte[i] = (byte) i;
        }
        byte[] large = new byte[300_000];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) ('a' + i % 26);
        }
        return Stream.of(
                json("additional appended to a compact body", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}",
                        "{\"username\":\"alice\",\"password\":\"wonderland-1865\",\"additional\":\"" + ADDITIONAL + "\"}"),
                json("additional as the first member", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}",
                        "{\"additional\":\"" + ADDITIONAL + "\",\"username\":\"alice\",\"password\":\"wonderland-1865\"}"),
                json("additional in the middle", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}",
                        "{\"username\":\"alice\",\"additional\":\"" + ADDITIONAL + "\",\"password\":\"wonderland-1865\"}"),
                json("additional in a pretty-printed body", "{\n  \"username\": \"alice\",\n  \"password\": \"wonderland-1865\"\n}",
                        "{\n  \"username\": \"alice\",\n  \"password\": \"wonderland-1865\",\n  \"additional\": \"" + ADDITIONAL + "\"\n}"),
                json("additional as the only member", "{}", "{\"additional\":\"" + ADDITIONAL + "\"}"),
                json("number formats, escapes and non-ASCII text are not rewritten",
                        "{\"n\":1.0,\"e\":1E+3,\"z\":-0,\"u\":\"\\u3042\\/\",\"s\":\"あいう\"  ,\"t\":[ 1 , 2 ]}",
                        "{\"n\":1.0,\"e\":1E+3,\"z\":-0,\"u\":\"\\u3042\\/\",\"s\":\"あいう\"  ,\"t\":[ 1 , 2 ],\"additional\":\"" + ADDITIONAL + "\"}"),
                json("a nested member with the same name stays", "{\"profile\":{\"additional\":\"keep\"}}",
                        "{\"profile\":{\"additional\":\"keep\"},\"additional\":\"" + ADDITIONAL + "\"}"),
                json("JSON without additional", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}",
                        "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}"),
                json("invalid JSON is passed on as it is", "{\"username\":\"alice\",", "{\"username\":\"alice\","),
                new RequestCase("additional in a chunked JSON body", "POST /api/login HTTP/1.1",
                        "Content-Type: application/json; charset=utf-8\r\n", bytes("{\"a\":1}"),
                        bytes("{\"a\":1,\"additional\":\"" + ADDITIONAL + "\"}"), true),
                new RequestCase("additional in a vendor JSON type", "PUT /api/users/alice HTTP/1.1",
                        "Content-Type: application/vnd.example+json\r\n", bytes("{\"a\":1}"),
                        bytes("{\"a\":1,\"additional\":\"" + ADDITIONAL + "\"}"), false),
                same("GET without query", "GET /api/users/alice HTTP/1.1", "", null),
                same("query string is not decoded or re-encoded",
                        "GET /api/search?q=a+b&x=%E3%81%82&y=a%2Bb&empty=&flag&dup=1&dup=2&enc=%2F%3F%26&eq=a=b&sp=a%20b HTTP/1.1", "", null),
                same("query with only a question mark", "GET /api/search? HTTP/1.1", "", null),
                same("encoded path and path parameters", "GET /api/items/a%20b;v=1/%E3%81%82/%7Euser HTTP/1.1", "", null),
                same("form body keeps its encoding and order", "POST /api/form-login HTTP/1.1",
                        "Content-Type: application/x-www-form-urlencoded\r\n",
                        bytes("username=alice+a&password=wonder%20land&z=1&a=%E3%81%82&additional=kept")),
                same("form body with a query string", "POST /api/form-login?next=%2Fhome&username=q HTTP/1.1",
                        "Content-Type: application/x-www-form-urlencoded\r\n", bytes("username=alice&password=x")),
                same("binary body with every byte value", "POST /api/upload HTTP/1.1",
                        "Content-Type: application/octet-stream\r\n", everyByte),
                same("large body", "POST /api/upload HTTP/1.1", "Content-Type: text/plain\r\n", large),
                new RequestCase("chunked body without JSON", "POST /api/upload HTTP/1.1",
                        "Content-Type: application/octet-stream\r\n", everyByte, everyByte, true),
                same("body without a content type", "POST /api/upload HTTP/1.1", "", bytes("plain bytes")),
                same("repeated, mixed-case and empty headers", "GET /api/users/alice HTTP/1.1",
                        "X-Dup: first\r\nX-Other: between\r\nX-Dup: second\r\nx-LoWeR-uPPer: MiXed Value\r\nX-Empty:\r\n"
                                + "Accept: application/json, text/plain;q=0.5\r\nAccept-Language: ja,en;q=0.8\r\n",
                        null),
                same("forwarding headers set by the client pass through", "GET /api/users/alice HTTP/1.1",
                        "X-Forwarded-For: 203.0.113.7\r\nX-Forwarded-Proto: https\r\nX-Forwarded-Host: old.example.com\r\n"
                                + "Forwarded: for=203.0.113.7;proto=https\r\nVia: 1.1 edge\r\nX-Request-Id: 42\r\n",
                        null),
                same("credentials and cookies pass through", "GET /api/users/alice HTTP/1.1",
                        "Authorization: Bearer abc.def.ghi\r\nCookie: a=1; b=2\r\nCookie: c=3\r\n", null),
                same("no User-Agent, Accept or Accept-Encoding is invented", "GET /api/users/alice HTTP/1.1", "", null),
                same("Accept-Encoding and User-Agent from the client are kept", "GET /api/users/alice HTTP/1.1",
                        "User-Agent: old-client/1.0\r\nAccept-Encoding: gzip, br\r\nAccept: */*\r\n", null),
                same("conditional and range headers", "GET /api/http/binary HTTP/1.1",
                        "If-None-Match: \"binary-v1\"\r\nIf-Modified-Since: Sat, 12 Dec 2026 00:00:00 GMT\r\nRange: bytes=0-9\r\n", null),
                same("DELETE without a body has no Content-Length", "DELETE /api/users/alice HTTP/1.1", "", null),
                same("POST without a body or Content-Length", "POST /api/users/alice/reset HTTP/1.1", "", null),
                same("POST with an empty body", "POST /api/users/alice/reset HTTP/1.1", "", new byte[0]),
                same("PUT", "PUT /api/users/alice/password HTTP/1.1", "Content-Type: application/json\r\n",
                        bytes("{\"password\":\"new-secret-1\"}")),
                same("PATCH", "PATCH /api/users/alice HTTP/1.1", "Content-Type: application/merge-patch+json\r\n",
                        bytes("{\"email\":null}")),
                same("OPTIONS", "OPTIONS /api/users HTTP/1.1", "", null),
                same("CORS preflight is the upstream's to answer", "OPTIONS /api/users HTTP/1.1",
                        "Origin: https://app.example.com\r\nAccess-Control-Request-Method: POST\r\n"
                                + "Access-Control-Request-Headers: content-type\r\n", null),
                same("CORS request with Origin", "POST /api/login HTTP/1.1",
                        "Origin: https://app.example.com\r\nContent-Type: application/json\r\n", bytes("{\"a\":1}")),
                same("HEAD", "HEAD /api/users/alice HTTP/1.1", "", null),
                same("GET with a body", "GET /api/search HTTP/1.1", "Content-Type: application/json\r\n",
                        bytes("{\"q\":1}")),
                same("lines of one name separated by another keep their places and spelling", "GET /api/users/alice HTTP/1.1",
                        "X-A: 1\r\nX-B: 2\r\nx-a: 3\r\nACCEPT: text/plain\r\nX-C: 4\r\naccept: application/json\r\n", null),
                same("path that a normaliser would rewrite", "GET /a/../b/./c//d HTTP/1.1", "", null),
                new RequestCase("large chunked upload is streamed", "PUT /api/upload HTTP/1.1",
                        "Content-Type: application/octet-stream\r\n", large, large, true),
                same("JSON sent as text/plain is not searched for additional", "POST /api/upload HTTP/1.1",
                        "Content-Type: text/plain\r\n", bytes("{\"a\":1,\"additional\":\"kept\"}")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requests")
    void upstreamReceivesTheSameRequestWithAndWithoutTheGateway(RequestCase test) throws IOException {
        RawHttp.exchange(upstream.port(),
                request(test.requestLine(), upstream.port(), test.headerLines(), test.oldBody(), test.chunked()));
        RawHttp.Message direct = upstream.onlyRequest().message();
        byte[] directWire = upstream.onlyRequest().wire();
        upstream.clear();

        RawHttp.exchange(gatewayPort,
                request(test.requestLine(), gatewayPort, test.headerLines(), test.newBody(), test.chunked()));
        RawHttp.Message throughGateway = upstream.onlyRequest().message();

        assertThat(throughGateway.canonical()).isEqualTo(direct.canonical());
        // Host, Connection and the body framing are this hop's, but keep the place and spelling the client gave
        // them, so every header line matches, not only the end-to-end ones.
        assertThat(lines(throughGateway)).isEqualTo(lines(direct));
        if (!test.chunked()) {
            // Without chunking the upstream receives the very same bytes. The one exception is optional
            // whitespace around a header value, which is not part of the value (RFC 9110 section 5.5) and which
            // every HTTP parser drops: "X-Empty:" arrives as "X-Empty: ".
            assertThat(withoutOptionalWhitespace(upstream.onlyRequest().wire()))
                    .isEqualTo(withoutOptionalWhitespace(directWire));
        }
        if (test.oldBody() != null) {
            assertThat(throughGateway.body()).isEqualTo(test.oldBody());
        }
        // the body framing the client chose is the framing the upstream sees
        assertThat(throughGateway.header("Content-Length")).isEqualTo(direct.header("Content-Length"));
        assertThat(throughGateway.header("Transfer-Encoding")).isEqualTo(direct.header("Transfer-Encoding"));
    }

    /** Scripted upstream responses, keyed by path. */
    private static final Map<String, byte[]> RESPONSES = responses();

    private static Map<String, byte[]> responses() {
        byte[] everyByte = new byte[256];
        for (int i = 0; i < everyByte.length; i++) {
            everyByte[i] = (byte) i;
        }
        byte[] large = new byte[1_000_000];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) ('A' + i % 26);
        }
        String date = "Date: Sun, 13 Dec 2026 00:00:00 GMT\r\n";
        Map<String, byte[]> responses = new LinkedHashMap<>();
        responses.put("/r/json", response("200", "Content-Type: application/json\r\n", bytes("{\"id\":1,\"name\":\"あ\"}")));
        responses.put("/r/json-charset", response("200", "Content-Type: application/json;charset=UTF-8\r\n", bytes("{\"id\":1}")));
        responses.put("/r/empty-200", response("200", "", new byte[0]));
        responses.put("/r/created", response("201", "Location: /api/users/carol\r\nContent-Type: application/json\r\n", bytes("{\"id\":\"u-1\"}")));
        responses.put("/r/no-content", bytes("HTTP/1.1 204 \r\n" + date + "\r\n"));
        responses.put("/r/not-modified", bytes("HTTP/1.1 304 \r\nETag: \"v1\"\r\nCache-Control: max-age=60\r\n" + date + "\r\n"));
        responses.put("/r/redirect", response("302", "Location: http://other.example.com/next?x=1\r\n", new byte[0]));
        responses.put("/r/see-other", response("303", "Location: /relative/path\r\n", new byte[0]));
        responses.put("/r/unauthorized", response("401", "WWW-Authenticate: Bearer realm=\"api\", error=\"invalid_token\"\r\nContent-Type: application/json\r\n", bytes("{\"error\":\"invalid_credentials\"}")));
        responses.put("/r/not-found", response("404", "Content-Type: application/problem+json\r\n", bytes("{\"status\":404}")));
        responses.put("/r/unprocessable", response("422", "Content-Type: application/json\r\n", bytes("{\"error\":\"weak_password\"}")));
        responses.put("/r/too-many", response("429", "Retry-After: 30\r\n", new byte[0]));
        responses.put("/r/server-error", response("500", "Content-Type: application/json\r\n", bytes("{\"error\":\"internal_error\"}")));
        responses.put("/r/unavailable", response("503", "Retry-After: 120\r\nContent-Type: text/plain\r\n", bytes("down")));
        responses.put("/r/unassigned-status", response("299", "Content-Type: text/plain\r\n", bytes("odd")));
        responses.put("/r/cookies", response("200", "Set-Cookie: session=abc; Path=/; HttpOnly\r\nSet-Cookie: theme=dark; Max-Age=3600\r\nContent-Type: text/plain\r\n", bytes("cookies")));
        responses.put("/r/headers", response("200", "X-Multi: first\r\nX-Between: 1\r\nX-Multi: second\r\nx-LoWeR-uPPer: MiXed Value\r\nX-Empty:\r\n"
                + "Cache-Control: no-store, max-age=0\r\nVary: Accept-Encoding, Origin\r\nETag: W/\"abc\"\r\nLast-Modified: Sat, 12 Dec 2026 00:00:00 GMT\r\n"
                + "Content-Language: ja\r\nContent-Disposition: attachment; filename=\"a b.txt\"\r\nServer: legacy/1.0\r\nX-Forwarded-For: 198.51.100.1\r\n"
                + "Access-Control-Allow-Origin: *\r\nStrict-Transport-Security: max-age=31536000\r\nContent-Type: text/plain\r\n", bytes("headers")));
        responses.put("/r/gzip", response("200", "Content-Encoding: gzip\r\nVary: Accept-Encoding\r\nContent-Type: application/json\r\n", gzip("{\"compressed\":true}")));
        responses.put("/r/binary", response("200", "Content-Type: application/octet-stream\r\n", everyByte));
        responses.put("/r/large", response("200", "Content-Type: text/plain\r\n", large));
        responses.put("/r/chunked", bytes("HTTP/1.1 200 \r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n" + date
                + "\r\n6\r\npart-1\r\n6\r\npart-2\r\n0\r\n\r\n"));
        responses.put("/r/chunked-empty", bytes("HTTP/1.1 200 \r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n" + date + "\r\n0\r\n\r\n"));
        responses.put("/r/no-content-type", response("200", "", bytes("no type")));
        responses.put("/r/latin1-body", response("200", "Content-Type: text/plain;charset=ISO-8859-1\r\n", new byte[] { (byte) 0xe9, (byte) 0xe8 }));
        responses.put("/r/event-stream", bytes("HTTP/1.1 200 \r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n" + date
                + "\r\n9\r\ndata: 1\n\n\r\n9\r\ndata: 2\n\n\r\n0\r\n\r\n"));
        // what the servlet API would rewrite: spacing, quoting and order of Content-Type parameters
        responses.put("/r/content-type-spacing", response("200", "Content-Type: text/plain; charset=utf-8\r\n", bytes("ok")));
        responses.put("/r/content-type-quoted", response("200", "Content-Type: text/html;charset=\"UTF-8\"\r\n", bytes("ok")));
        responses.put("/r/content-type-parameters", response("200", "Content-Type: multipart/mixed; boundary=\"a b\"; charset=utf-8; x=1\r\n", bytes("ok")));
        responses.put("/r/content-type-invalid", response("200", "Content-Type: not a media type\r\n", bytes("ok")));
        responses.put("/r/content-type-lower-case-name", response("200", "content-type: application/json\r\ncontent-language: en\r\n", bytes("{}")));
        // lines of one name separated by another, each with its own spelling
        responses.put("/r/interleaved", response("200", "X-A: 1\r\nX-B: 2\r\nx-a: 3\r\nSet-Cookie: a=1\r\nX-C: 4\r\nSet-Cookie: b=2\r\n", bytes("ok")));
        // validators that a framework would evaluate itself
        responses.put("/r/etag-200", response("200", "ETag: \"v1\"\r\nLast-Modified: Sat, 12 Dec 2026 00:00:00 GMT\r\nContent-Type: text/plain\r\n", bytes("fresh copy")));
        responses.put("/r/last-modified-odd", response("200", "Last-Modified: yesterday at noon\r\nExpires: -1\r\nContent-Type: text/plain\r\n", bytes("ok")));
        responses.put("/r/latin1-header", RawHttp.concat("HTTP/1.1 200 \r\nX-Name: caf".getBytes(StandardCharsets.ISO_8859_1),
                new byte[] { (byte) 0xe9 }, "\r\nContent-Length: 2\r\nDate: Sun, 13 Dec 2026 00:00:00 GMT\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1)));
        return responses;
    }

    static Stream<String> responsePaths() {
        return RESPONSES.keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("responsePaths")
    void clientReceivesTheSameResponseWithAndWithoutTheGateway(String path) throws IOException {
        upstream.respondWith(request -> RESPONSES.get(path));

        // the client asks conditionally; whether that makes the answer 200 or 304 is for the upstream to say
        String conditions = "If-None-Match: \"v1\"\r\nIf-Modified-Since: Sun, 13 Dec 2026 00:00:00 GMT\r\n";
        RawHttp.Message direct = RawHttp.parseResponse(
                RawHttp.exchange(upstream.port(), request("GET " + path + " HTTP/1.1", upstream.port(), conditions, null, false)), false);
        RawHttp.Message throughGateway = RawHttp.parseResponse(
                RawHttp.exchange(gatewayPort, request("GET " + path + " HTTP/1.1", gatewayPort, conditions, null, false)), false);

        assertThat(throughGateway.canonical()).isEqualTo(direct.canonical());
        // a response that came with a length leaves with that length; one that came chunked leaves chunked
        assertThat(throughGateway.header("Content-Length")).isEqualTo(direct.header("Content-Length"));
        assertThat(throughGateway.header("Transfer-Encoding")).isEqualTo(direct.header("Transfer-Encoding"));
    }

    @Test
    void headResponseKeepsItsContentLengthAndHasNoBody() throws IOException {
        upstream.respondWith(request -> bytes("HTTP/1.1 200 \r\nContent-Type: application/json\r\nContent-Length: 1234\r\n"
                + "Date: Sun, 13 Dec 2026 00:00:00 GMT\r\n\r\n"));

        RawHttp.Message direct = RawHttp.parseResponse(
                RawHttp.exchange(upstream.port(), request("HEAD /api/users/alice HTTP/1.1", upstream.port(), "", null, false)), true);
        RawHttp.Message throughGateway = RawHttp.parseResponse(
                RawHttp.exchange(gatewayPort, request("HEAD /api/users/alice HTTP/1.1", gatewayPort, "", null, false)), true);

        assertThat(throughGateway.canonical()).isEqualTo(direct.canonical());
        assertThat(throughGateway.header("Content-Length")).isEqualTo("1234");
    }

    @Test
    void additionalNeverReachesTheUpstream() throws IOException {
        byte[] body = bytes("{\"username\":\"alice\",\"password\":\"wonderland-1865\",\"additional\":\"" + ADDITIONAL + "\"}");
        RawHttp.exchange(gatewayPort, request("POST /api/login?trace=" + ADDITIONAL + " HTTP/1.1", gatewayPort,
                "Content-Type: application/json\r\n", body, false));

        StubUpstream.Received received = upstream.onlyRequest();
        assertThat(new String(received.message().body(), StandardCharsets.UTF_8))
                .isEqualTo("{\"username\":\"alice\",\"password\":\"wonderland-1865\"}");
        assertThat(received.message().header("Content-Length")).isEqualTo("49");
    }

    @Test
    void headersNamedInConnectionAreNotForwarded() throws IOException {
        byte[] raw = bytes("GET /api/users/alice HTTP/1.1\r\nHost: 127.0.0.1:" + gatewayPort + "\r\n"
                + "X-Hop: for-the-gateway-only\r\nX-End: kept\r\nConnection: close, X-Hop\r\n\r\n");
        RawHttp.exchange(gatewayPort, raw);

        RawHttp.Message received = upstream.onlyRequest().message();
        assertThat(received.header("X-Hop")).isNull();
        assertThat(received.header("X-End")).isEqualTo("kept");
    }

    @Test
    void upstreamRedirectIsNotFollowed() throws IOException {
        upstream.respondWith(request -> response("302", "Location: /elsewhere\r\n", new byte[0]));
        RawHttp.Message response = RawHttp.parseResponse(
                RawHttp.exchange(gatewayPort, request("GET /start HTTP/1.1", gatewayPort, "", null, false)), false);

        assertThat(response.status()).isEqualTo(302);
        assertThat(upstream.requests()).hasSize(1);
    }

    @Test
    void answersBadGatewayWhenTheUpstreamClosesWithoutAResponse() throws IOException {
        upstream.respondWith(request -> new byte[0]);
        RawHttp.Message response = RawHttp.parseResponse(
                RawHttp.exchange(gatewayPort, request("GET /api/users/alice HTTP/1.1", gatewayPort, "", null, false)), false);

        assertThat(response.status()).isEqualTo(502);
        assertThat(response.header("Content-Type")).isEqualTo("application/problem+json");
    }

    private static String withoutOptionalWhitespace(byte[] wire) {
        String text = new String(wire, StandardCharsets.ISO_8859_1);
        int headEnd = text.indexOf("\r\n\r\n");
        String head = text.substring(0, headEnd).replaceAll("(?m)^([^:\r\n]+):[ \t]*(.*?)[ \t]*$", "$1: $2");
        return head + text.substring(headEnd);
    }

    private static java.util.List<String> lines(RawHttp.Message message) {
        return message.headers().stream().map(header -> header[0] + ": " + header[1]).toList();
    }

    @Test
    void anUpstream200IsNotTurnedInto304() throws IOException {
        upstream.respondWith(request -> response("200", "ETag: \"v1\"\r\nContent-Type: text/plain\r\n", bytes("fresh copy")));
        for (int i = 0; i < 3; i++) {
            RawHttp.Message response = RawHttp.parseResponse(RawHttp.exchange(gatewayPort,
                    request("GET /api/http/binary HTTP/1.1", gatewayPort, "If-None-Match: \"v1\"\r\n", null, false)), false);
            assertThat(response.status()).isEqualTo(200);
            assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("fresh copy");
        }
    }

    @Test
    void expectContinueIsAnsweredByTheUpstreamForStreamedBodies() throws IOException {
        // The upstream refuses without asking for the body. The gateway must not have invited the client to send it.
        upstream.respondWith(request -> response("417", "", new byte[0]));
        byte[] head = bytes("PUT /api/upload HTTP/1.1\r\nHost: 127.0.0.1:" + gatewayPort + "\r\n"
                + "Content-Type: application/octet-stream\r\nContent-Length: 5\r\nExpect: 100-continue\r\nConnection: close\r\n\r\n");
        String answer = new String(RawHttp.exchange(gatewayPort, head), StandardCharsets.ISO_8859_1);

        assertThat(answer).startsWith("HTTP/1.1 417 ");
        assertThat(answer).doesNotContain("HTTP/1.1 100");
    }

    @Test
    void aJsonBodyLargerThanTheMemoryLimitIsRefused() throws IOException {
        byte[] body = new byte[11 * 1024 * 1024];
        java.util.Arrays.fill(body, (byte) ' ');
        body[0] = '{';
        body[body.length - 1] = '}';
        RawHttp.Message response = RawHttp.parseResponse(RawHttp.exchange(gatewayPort, request("POST /api/login HTTP/1.1",
                gatewayPort, "Content-Type: application/json\r\n", body, false)), false);

        assertThat(response.status()).isEqualTo(413);
        assertThat(upstream.requests()).isEmpty();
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
