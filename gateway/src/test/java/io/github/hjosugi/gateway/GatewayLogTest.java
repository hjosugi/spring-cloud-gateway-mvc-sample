package io.github.hjosugi.gateway;

import static io.github.hjosugi.gateway.support.GatewayTestSupport.request;
import static io.github.hjosugi.gateway.support.RawHttp.bytes;
import static io.github.hjosugi.gateway.support.StubUpstream.response;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import io.github.hjosugi.gateway.support.RawHttp;
import io.github.hjosugi.gateway.support.StubUpstream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two kinds of log, read back from the gateway's standard output: the exchange log, masked at all four
 * points, and the wiretap, which shows the same four points unmasked and byte for byte.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class GatewayLogTest {

    private static final StubUpstream upstream = new StubUpstream();

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String[] SECRETS = { "wonderland-1865", "query-secret", "aGVhZGVyLXNlY3JldA", "cookie-secret",
            "response-secret", "set-cookie-secret" };

    @LocalServerPort
    private int gatewayPort;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("gateway.upstream.uri", () -> "http://127.0.0.1:" + upstream.port());
        registry.add("management.server.port", () -> "0");
    }

    @Test
    void fourMaskedPointsAndFourUnmaskedTaps(CapturedOutput output) throws IOException {
        upstream.clear();
        upstream.respondWith(request -> response("200",
                "Content-Type: application/json\r\nSet-Cookie: session=set-cookie-secret; HttpOnly\r\n",
                bytes("{\"username\":\"alice\",\"password\":\"response-secret\"}")));
        byte[] sent = request("POST /api/login?password=query-secret&x=1 HTTP/1.1", gatewayPort,
                "Content-Type: application/json\r\nAuthorization: Basic aGVhZGVyLXNlY3JldA==\r\nCookie: sid=cookie-secret\r\n",
                bytes("{\"username\":\"alice\",\"password\":\"wonderland-1865\",\"additional\":\"aB3dE5fG7h\"}"), false);

        byte[] received = RawHttp.exchange(gatewayPort, sent);

        await().atMost(Duration.ofSeconds(10)).until(() -> events(output, "gateway.exchange").size() == 4);
        List<JsonNode> exchange = events(output, "gateway.exchange");

        assertThat(exchange).extracting(event -> event.get("point").asString()).containsExactly("client_to_gateway",
                "gateway_to_sample_api", "sample_api_to_gateway", "gateway_to_client");
        assertThat(exchange).extracting(event -> event.get("exchange_id").asString()).containsOnly(
                exchange.get(0).get("exchange_id").asString());
        for (JsonNode event : exchange) {
            assertThat(event.toString()).as(event.get("point").asString()).doesNotContain(SECRETS);
        }
        assertThat(exchange.get(0).get("target").asString()).isEqualTo("/api/login?password=****&x=1");
        assertThat(exchange.get(0).get("body").asString())
                .isEqualTo("{\"username\":\"alice\",\"password\":\"****\",\"additional\":\"aB3dE5fG7h\"}");
        assertThat(exchange.get(1).get("body").asString()).isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
        assertThat(exchange.get(2).get("body").asString()).isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
        assertThat(exchange.get(3).get("body").asString()).isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
        assertThat(exchange.get(0).get("headers").toString()).contains("Authorization: Basic ****", "Cookie: ****");
        assertThat(exchange.get(3).get("headers").toString()).contains("Set-Cookie: ****");

        // The taps reproduce the wire: what the client sent and received, and what the upstream received and sent.
        List<JsonNode> wiretap = events(output, "gateway.wiretap");
        assertThat(tapped(wiretap, "client_to_gateway")).isEqualTo(sent);
        assertThat(tapped(wiretap, "gateway_to_sample_api")).isEqualTo(upstream.onlyRequest().wire());
        assertThat(tapped(wiretap, "sample_api_to_gateway")).isEqualTo(upstream.responses().get(0));
        assertThat(tapped(wiretap, "gateway_to_client")).isEqualTo(received);

        assertThat(new String(tapped(wiretap, "client_to_gateway"), StandardCharsets.UTF_8)).contains("wonderland-1865",
                "aB3dE5fG7h");
        assertThat(new String(tapped(wiretap, "gateway_to_sample_api"), StandardCharsets.UTF_8))
                .contains("wonderland-1865").doesNotContain("additional");
        List<Long> sequence = wiretap.stream().map(event -> event.get("wiretap_seq").asLong()).toList();
        assertThat(sequence).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void everyLineOnStandardOutputIsOneJsonEvent(CapturedOutput output) throws IOException {
        RawHttp.exchange(gatewayPort, request("GET /api/users/alice HTTP/1.1", gatewayPort, "", null, false));
        await().atMost(Duration.ofSeconds(10)).until(() -> events(output, "gateway.exchange").size() == 4);

        for (String line : output.getOut().split("\n")) {
            if (!line.isBlank()) {
                assertThat(JSON.readTree(line).get("level")).as(line).isNotNull();
            }
        }
    }

    private static List<JsonNode> events(CapturedOutput output, String logger) {
        List<JsonNode> events = new ArrayList<>();
        for (String line : output.getOut().split("\n")) {
            if (line.startsWith("{") && line.contains("\"logger_name\":\"" + logger + "\"")) {
                events.add(JSON.readTree(line));
            }
        }
        return events;
    }

    private static byte[] tapped(List<JsonNode> wiretap, String point) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (JsonNode event : wiretap) {
            if (event.get("wiretap_point").asString().equals(point)) {
                String data = event.get("wiretap_data").asString();
                bytes.writeBytes(event.get("wiretap_encoding").asString().equals("base64") ? Base64.getDecoder().decode(data)
                        : data.getBytes(StandardCharsets.UTF_8));
            }
        }
        return bytes.toByteArray();
    }
}
