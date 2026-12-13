package io.github.hjosugi.gateway.logging;

import java.util.List;

import io.github.hjosugi.gateway.GatewaySettings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Writes one structured log event at each of the four points a request and its response pass:
 * client to gateway, gateway to upstream, upstream to gateway and gateway to client.
 * Secrets are masked at all four.
 */
public class ExchangeLog {

    private final Logger log;

    private final String upstreamName;

    private final boolean enabled;

    private final SecretMasker masker;

    private final long maxBodyBytes;

    public ExchangeLog(GatewaySettings settings) {
        GatewaySettings.ExchangeLog config = settings.exchangeLog();
        this.log = LoggerFactory.getLogger(config.logger());
        this.upstreamName = settings.upstream().name();
        this.enabled = config.enabled();
        this.masker = new SecretMasker(config.maskKeys(), config.maskHeaders(), config.maskValue());
        this.maxBodyBytes = config.maxBodySize().toBytes();
    }

    public boolean enabled() {
        return enabled;
    }

    /** How many body bytes to keep for the log when the body is not held in memory anyway. */
    public long maxBodyBytes() {
        return maxBodyBytes;
    }

    /**
     * @param target request target as on the request line: path and, if present, {@code ?query}
     * @param headers header lines in the order they were received or sent
     * @param body the body, or its beginning
     * @param bodyBytes the full length of the body
     */
    public void request(Hop hop, String exchangeId, String method, String target, List<HeaderLine> headers,
            byte[] body, long bodyBytes) {
        if (!enabled) {
            return;
        }
        String maskedTarget = maskTarget(target);
        LoggingEventBuilder event = log.atInfo()
                .addKeyValue("exchange_id", exchangeId)
                .addKeyValue("point", hop.id(upstreamName))
                .addKeyValue("kind", "request")
                .addKeyValue("method", method)
                .addKeyValue("target", maskedTarget);
        withMessage(event, headers, body, bodyBytes).log("[{}/4 {}] {} {}", hop.ordinal() + 1,
                hop.label(upstreamName), method, maskedTarget);
    }

    public void response(Hop hop, String exchangeId, int status, List<HeaderLine> headers, byte[] body,
            long bodyBytes) {
        if (!enabled) {
            return;
        }
        LoggingEventBuilder event = log.atInfo()
                .addKeyValue("exchange_id", exchangeId)
                .addKeyValue("point", hop.id(upstreamName))
                .addKeyValue("kind", "response")
                .addKeyValue("status", status);
        withMessage(event, headers, body, bodyBytes).log("[{}/4 {}] {}", hop.ordinal() + 1,
                hop.label(upstreamName), status);
    }

    private LoggingEventBuilder withMessage(LoggingEventBuilder event, List<HeaderLine> headers, byte[] body,
            long bodyBytes) {
        SecretMasker.MaskedBody masked = masker.maskBody(body, bodyBytes == body.length,
                HeaderLine.first(headers, "Content-Type"), HeaderLine.first(headers, "Content-Encoding"),
                maxBodyBytes);
        return event.addKeyValue("headers", masker.maskHeaders(headers))
                .addKeyValue("body", masked.text())
                .addKeyValue("body_encoding", masked.encoding())
                .addKeyValue("body_bytes", bodyBytes)
                .addKeyValue("body_truncated", masked.truncated() || bodyBytes > body.length);
    }

    private String maskTarget(String target) {
        int query = target.indexOf('?');
        return query < 0 ? target : target.substring(0, query + 1) + masker.maskPairs(target.substring(query + 1));
    }
}
