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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "management.server.port=0",
        "sample-api.capture.enabled=true", "sample-api.capture.token=test-token" })
class SampleApiTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    private HttpResponse<String> post(String path, String json, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void logsInWithTheRightPassword() throws Exception {
        HttpResponse<String> ok = post("/api/login", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}");
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.body()).contains("\"displayName\":\"Alice Liddell\"").doesNotContain("wonderland");

        assertThat(post("/api/login", "{\"username\":\"alice\",\"password\":\"wrong\"}").statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsAFieldItDoesNotKnow() throws Exception {
        HttpResponse<String> response = post("/api/login",
                "{\"username\":\"alice\",\"password\":\"wonderland-1865\",\"additional\":\"aB3dE5fG7h\"}");
        assertThat(response.statusCode()).isEqualTo(400);
    }

    @Test
    void theSameRequestGetsTheSameResponse() throws Exception {
        String first = get("/api/users/alice").body();
        assertThat(get("/api/users/alice").body()).isEqualTo(first);
        assertThat(get("/api/users/nobody").body()).isEqualTo(get("/api/users/nobody").body());
        assertThat(get("/no/such/path").body()).isEqualTo(get("/no/such/path").body());
    }

    @Test
    void capturesNeedTheTokenAndHoldNoBody() throws Exception {
        post("/api/login", "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}", "X-Capture-Id", "case-1");

        assertThat(get("/__capture/case-1").statusCode()).isEqualTo(403);
        assertThat(get("/__capture/case-1", "X-Capture-Token", "wrong").statusCode()).isEqualTo(403);

        HttpResponse<String> captures = get("/__capture/case-1", "X-Capture-Token", "test-token");
        assertThat(captures.statusCode()).isEqualTo(200);
        assertThat(captures.body()).contains("\"requestUri\":\"/api/login\"", "\"bodyLength\":49",
                "\"bodySha256\":\"" + Digests.sha256Hex("{\"username\":\"alice\",\"password\":\"wonderland-1865\"}") + "\"")
                .doesNotContain("wonderland");
    }

    @Test
    void echoReturnsADigestAndNotTheBody() throws Exception {
        HttpResponse<String> echo = post("/api/echo/a?x=1", "{\"password\":\"wonderland-1865\"}");
        assertThat(echo.body()).contains("\"requestUri\":\"/api/echo/a\"", "\"queryString\":\"x=1\"", "\"bodyLength\":30")
                .doesNotContain("wonderland");
    }
}
