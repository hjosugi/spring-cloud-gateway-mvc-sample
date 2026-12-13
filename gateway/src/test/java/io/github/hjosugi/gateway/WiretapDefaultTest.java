package io.github.hjosugi.gateway;

import static io.github.hjosugi.gateway.support.GatewayTestSupport.request;
import static io.github.hjosugi.gateway.support.RawHttp.bytes;
import static io.github.hjosugi.gateway.support.StubUpstream.response;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.hjosugi.gateway.support.RawHttp;
import io.github.hjosugi.gateway.support.StubUpstream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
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
 * The wiretap writes passwords as they were sent, so a gateway started without
 * the setting must not write it, while the masked exchange log is still there.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Isolated
@ExtendWith(OutputCaptureExtension.class)
class WiretapDefaultTest {

	private static final StubUpstream upstream = new StubUpstream();

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@LocalServerPort
	private int gatewayPort;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("gateway.upstream.uri", () -> "http://127.0.0.1:" + upstream.port());
		registry.add("management.server.port", () -> "0");
	}

	@Test
	void nothingIsTappedUnlessTheWiretapIsSwitchedOn(CapturedOutput output) throws IOException {
		upstream.clear();
		upstream.respondWith(request -> response("200", "Content-Type: application/json\r\n",
				bytes("{\"token\":\"response-secret\"}")));
		String body = "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}";
		RawHttp.exchange(gatewayPort, request("POST /api/login HTTP/1.1", gatewayPort,
				"Content-Type: application/json\r\n", bytes(body), false));

		await().atMost(Duration.ofSeconds(10)).until(() -> events(output, "gateway.exchange").size() == 4);
		List<JsonNode> exchange = events(output, "gateway.exchange");
		assertThat(exchange).extracting(event -> event.get("point").asString()).containsExactly("client_to_gateway",
				"gateway_to_sample_api", "sample_api_to_gateway", "gateway_to_client");
		assertThat(exchange.get(0).get("body").asString()).isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
		assertThat(events(output, "gateway.wiretap")).isEmpty();
		assertThat(output.getOut()).doesNotContain("wonderland-1865");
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
}
