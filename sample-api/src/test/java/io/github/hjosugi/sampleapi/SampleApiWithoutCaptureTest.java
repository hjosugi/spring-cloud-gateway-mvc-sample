package io.github.hjosugi.sampleapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The request capture is off unless switched on. The API must then start and
 * serve, and nothing may read back requests, with or without a token.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class SampleApiWithoutCaptureTest {

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Test
	void servesRequestsAndKeepsNoCaptures() throws Exception {
		HttpResponse<String> login = post("/api/login", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}");
		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(get("/api/users/alice").statusCode()).isEqualTo(200);

		assertThat(get("/__capture/case-1").statusCode()).isEqualTo(404);
		assertThat(get("/__capture/case-1", "X-Capture-Token", "local-capture-token").statusCode()).isEqualTo(404);
	}

	private HttpResponse<String> post(String path, String json) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> get(String path, String... headers) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
		for (int i = 0; i < headers.length; i += 2) {
			request.header(headers[i], headers[i + 1]);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
