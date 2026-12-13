package io.github.hjosugi.gateway.wiretap;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;

import io.github.hjosugi.gateway.GatewaySettings;
import io.github.hjosugi.gateway.logging.Hop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs the bytes that cross the gateway's sockets, as they are: nothing is masked, parsed or reordered.
 *
 * <p>Spring Cloud Gateway on WebFlux gets this from Reactor Netty's wiretap. The servlet stack has no equivalent,
 * so the gateway taps its two sockets itself: Tomcat's channel on the client side and the HTTP client's socket on
 * the upstream side.
 *
 * <p>Each event carries the bytes of one socket read or write. They are logged as text when they are valid UTF-8
 * and as Base64 otherwise, so the original bytes can always be recovered. {@code wiretap_seq} counts the events of
 * this process; a log pipeline does not keep the order of events with the same timestamp, the counter does.
 */
public final class Wiretap {

    private final Logger log;

    private final boolean enabled;

    private final String upstreamName;

    private final AtomicLong sequence = new AtomicLong();

    public Wiretap(GatewaySettings settings) {
        this.log = LoggerFactory.getLogger(settings.wiretap().logger());
        this.enabled = settings.wiretap().enabled();
        this.upstreamName = settings.upstream().name();
    }

    public boolean enabled() {
        return enabled;
    }

    public void bytes(Hop hop, String connection, byte[] bytes, int offset, int length) {
        if (length > 0 && log.isInfoEnabled()) {
            report(hop, connection, ByteBuffer.wrap(bytes, offset, length));
        }
    }

    /** Logs {@code length} bytes of {@code buffer} starting at {@code position}, without moving the buffer. */
    public void bytes(Hop hop, String connection, ByteBuffer buffer, int position, int length) {
        if (length > 0 && log.isInfoEnabled()) {
            report(hop, connection, buffer.duplicate().position(position).limit(position + length));
        }
    }

    private void report(Hop hop, String connection, ByteBuffer bytes) {
        int length = bytes.remaining();
        String data;
        String encoding;
        try {
            data = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(bytes.duplicate())
                    .toString();
            encoding = "utf-8";
        }
        catch (CharacterCodingException ex) {
            data = StandardCharsets.ISO_8859_1.decode(Base64.getEncoder().encode(bytes.duplicate())).toString();
            encoding = "base64";
        }
        log.atInfo()
                .addKeyValue("wiretap_point", hop.id(upstreamName))
                .addKeyValue("wiretap_seq", sequence.incrementAndGet())
                .addKeyValue("wiretap_connection", connection)
                .addKeyValue("wiretap_bytes", length)
                .addKeyValue("wiretap_encoding", encoding)
                .addKeyValue("wiretap_data", data)
                .log("[wiretap {}] {}B", hop.label(upstreamName), length);
    }
}
