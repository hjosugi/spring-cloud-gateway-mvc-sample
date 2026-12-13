package io.github.hjosugi.gateway.additional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import io.github.hjosugi.gateway.GatewaySettings;
import io.github.hjosugi.gateway.json.JsonMemberRemover;
import io.github.hjosugi.gateway.logging.Exchange;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Route filter that takes the {@code additional} member out of a JSON request body.
 *
 * <p>The new client adds {@code additional} for the gateway. The upstream does not know the field and must
 * receive the request the old client would have sent, so the member is cut out of the original bytes; nothing
 * else in the body is rewritten.
 *
 * <p>This is the only place where a request body is read into memory, and it happens only for the media types
 * that can carry the member. Every other request keeps its body as a stream.
 */
public class RemoveAdditionalField implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    private final boolean enabled;

    private final String field;

    private final List<MediaType> mediaTypes;

    private final long maxBodyBytes;

    public RemoveAdditionalField(GatewaySettings settings) {
        GatewaySettings.Additional additional = settings.additional();
        this.enabled = additional.enabled();
        this.field = additional.field();
        this.mediaTypes = additional.mediaTypes();
        this.maxBodyBytes = additional.maxBodySize().toBytes();
    }

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next) throws Exception {
        HttpServletRequest servletRequest = request.servletRequest();
        Exchange exchange = Exchange.of(servletRequest);
        if (enabled && (exchange.hasContentLength() || exchange.isChunked())
                && canCarryTheMember(servletRequest.getContentType())) {
            byte[] body = readBody(exchange);
            if (body == null) {
                return tooLarge();
            }
            exchange.outgoingBody(JsonMemberRemover.removeFromRoot(body, field));
        }
        return next.handle(request);
    }

    private byte[] readBody(Exchange exchange) throws IOException {
        return exchange.readRequestBody(maxBodyBytes);
    }

    private boolean canCarryTheMember(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType actual = MediaType.parseMediaType(contentType);
            return mediaTypes.stream().anyMatch(candidate -> candidate.includes(actual));
        }
        catch (InvalidMediaTypeException ex) {
            return false;
        }
    }

    private ServerResponse tooLarge() {
        String problem = "{\"type\":\"about:blank\",\"title\":\"Content Too Large\",\"status\":413,"
                + "\"detail\":\"The request body is larger than the gateway reads into memory\"}";
        return ServerResponse.status(HttpStatus.CONTENT_TOO_LARGE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem.getBytes(StandardCharsets.UTF_8));
    }
}
