package io.github.hjosugi.sampleapi.capture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads back what {@link RequestCaptureFilter} recorded. Every call needs the
 * capture token. Component scanning registers this class, so it carries the
 * same condition as {@link CaptureConfiguration}: without it the application
 * would not start while the capture is off.
 */
@RestController
@ConditionalOnProperty(name = "sample-api.capture.enabled", havingValue = "true")
public class CaptureController {

	public static final String TOKEN_HEADER = "X-Capture-Token";

	public record Captures(String id, List<CapturedRequest> requests) {
	}

	private final CaptureStore store;

	private final byte[] token;

	public CaptureController(CaptureStore store, String token) {
		this.store = store;
		this.token = token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
	}

	@GetMapping(RequestCaptureFilter.CAPTURE_PATH_PREFIX + "{id}")
	Captures get(@PathVariable String id, @RequestHeader(name = TOKEN_HEADER, required = false) String presented) {
		requireToken(presented);
		return new Captures(id, store.get(id));
	}

	@DeleteMapping(RequestCaptureFilter.CAPTURE_PATH_PREFIX + "{id}")
	ResponseEntity<Void> delete(@PathVariable String id,
			@RequestHeader(name = TOKEN_HEADER, required = false) String presented) {
		requireToken(presented);
		store.remove(id);
		return ResponseEntity.noContent().build();
	}

	private void requireToken(String presented) {
		boolean matches = token.length > 0 && presented != null
				&& MessageDigest.isEqual(token, presented.getBytes(StandardCharsets.UTF_8));
		if (!matches) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN);
		}
	}
}
