package io.github.hjosugi.gateway.json;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Hides the values of secret fields before a request or response is written to the log. It never touches what is
 * forwarded.
 */
public final class SecretMasker {

    /**
     * @param text the body with secrets replaced; Base64 when the body is not UTF-8 text
     * @param encoding {@code utf-8} or {@code base64}
     */
    public record MaskedBody(String text, String encoding) {
    }

    private final Set<String> keys;

    private final String maskValue;

    private final byte[] jsonMask;

    private final List<Pattern> looseJson = new ArrayList<>();

    private final List<Pattern> looseForm = new ArrayList<>();

    private final List<Pattern> multipart = new ArrayList<>();

    public SecretMasker(List<String> keys, String maskValue) {
        this.keys = keys.stream().map(key -> key.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        this.maskValue = maskValue;
        this.jsonMask = ('"' + maskValue.replace("\\", "\\\\").replace("\"", "\\\"") + '"')
                .getBytes(StandardCharsets.UTF_8);
        for (String key : this.keys) {
            String quoted = Pattern.quote(key);
            looseJson.add(Pattern.compile("([\"']" + quoted + "[\"']\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"?|[^\\s,}\\]]+)",
                    Pattern.CASE_INSENSITIVE));
            looseForm.add(Pattern.compile("(?<![\\w%.-])(" + quoted + "=)([^&\\s]*)", Pattern.CASE_INSENSITIVE));
            multipart.add(Pattern.compile(
                    "(name=\"" + quoted + "\"[^\\r\\n]*\\r?\\n(?:[^\\r\\n]+\\r?\\n)*\\r?\\n)(.*?)(\\r?\\n--)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL));
        }
    }

    /** Masks a body. Valid JSON is masked member by member; anything else falls back to pattern matching. */
    public MaskedBody maskBody(byte[] body, String contentType) {
        if (body.length == 0) {
            return new MaskedBody("", "utf-8");
        }
        Optional<JsonDocument> json = JsonDocument.parse(body);
        if (json.isPresent()) {
            return new MaskedBody(new String(maskJson(body, json.get()), StandardCharsets.UTF_8), "utf-8");
        }
        Optional<String> text = decodeUtf8(body);
        if (text.isEmpty()) {
            return new MaskedBody(Base64.getEncoder().encodeToString(body), "base64");
        }
        if (contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            return new MaskedBody(maskPairs(text.get()), "utf-8");
        }
        return new MaskedBody(maskLoosely(text.get()), "utf-8");
    }

    /** Masks {@code name=value} pairs of a query string or a form body, keeping the original encoding of the rest. */
    public String maskPairs(String pairs) {
        if (pairs == null || pairs.isEmpty()) {
            return pairs;
        }
        StringBuilder masked = new StringBuilder(pairs.length());
        int start = 0;
        while (start <= pairs.length()) {
            int end = pairs.indexOf('&', start);
            if (end < 0) {
                end = pairs.length();
            }
            String pair = pairs.substring(start, end);
            int eq = pair.indexOf('=');
            if (eq >= 0 && keys.contains(decode(pair.substring(0, eq)).toLowerCase(Locale.ROOT))) {
                masked.append(pair, 0, eq + 1).append(maskValue);
            }
            else {
                masked.append(pair);
            }
            if (end < pairs.length()) {
                masked.append('&');
            }
            start = end + 1;
        }
        return masked.toString();
    }

    private byte[] maskJson(byte[] body, JsonDocument document) {
        ByteRanges replacements = new ByteRanges();
        for (JsonDocument.Member member : document.members()) {
            if (keys.contains(member.name().toLowerCase(Locale.ROOT))) {
                replacements.replace(member.valueStart(), member.valueEnd(), jsonMask);
            }
        }
        return replacements.isEmpty() ? body : replacements.applyTo(body);
    }

    private String maskLoosely(String text) {
        String masked = text;
        String jsonReplacement = "$1" + Matcher.quoteReplacement('"' + maskValue + '"');
        String plainReplacement = "$1" + Matcher.quoteReplacement(maskValue);
        for (Pattern pattern : looseJson) {
            masked = pattern.matcher(masked).replaceAll(jsonReplacement);
        }
        for (Pattern pattern : looseForm) {
            masked = pattern.matcher(masked).replaceAll(plainReplacement);
        }
        for (Pattern pattern : multipart) {
            masked = pattern.matcher(masked).replaceAll(plainReplacement + "$3");
        }
        return masked;
    }

    private static String decode(String encoded) {
        try {
            return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException ex) {
            return encoded;
        }
    }

    private static Optional<String> decodeUtf8(byte[] bytes) {
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString());
        }
        catch (CharacterCodingException ex) {
            return Optional.empty();
        }
    }
}
