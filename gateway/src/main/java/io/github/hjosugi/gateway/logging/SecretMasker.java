package io.github.hjosugi.gateway.logging;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import io.github.hjosugi.gateway.json.ByteRanges;
import io.github.hjosugi.gateway.json.JsonDocument;

import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/**
 * Hides secrets before a request or response is written to the log. It works on a copy for the log only; what is
 * forwarded is never touched.
 *
 * <p>The order matters. A body is masked first and cut to the log limit afterwards, because a cut body no longer
 * parses and a secret could slip through. A compressed body is unpacked for the log so that the secret inside can
 * be found. Bytes that cannot be turned into text are still searched before they are written as Base64.
 */
public final class SecretMasker {

    /**
     * @param text the body with secrets replaced
     * @param encoding how {@code text} relates to the bytes: {@code utf-8}, {@code base64}, a note such as
     * {@code utf-8 (unpacked from gzip)}, or {@code omitted (...)} when the body is left out
     * @param truncated the text was cut to the log limit
     */
    public record MaskedBody(String text, String encoding, boolean truncated) {
    }

    private static final Pattern CHARSET = Pattern.compile("charset\\s*=\\s*\"?([^\";\\s]+)", Pattern.CASE_INSENSITIVE);

    private final Set<String> keys;

    private final Set<String> headerNames;

    private final String maskValue;

    private final byte[] jsonMask;

    private final List<Pattern> looseJson = new ArrayList<>();

    private final List<Pattern> looseForm = new ArrayList<>();

    private final List<Pattern> multipart = new ArrayList<>();

    /**
     * @param keys field names whose values are secret, in JSON bodies, form bodies, query strings and headers
     * @param headerNames further headers whose values are secret
     */
    public SecretMasker(List<String> keys, List<String> headerNames, String maskValue) {
        this.keys = lowerCase(keys);
        this.headerNames = lowerCase(headerNames);
        this.maskValue = maskValue;
        this.jsonMask = ('"' + maskValue.replace("\\", "\\\\").replace("\"", "\\\"") + '"')
                .getBytes(StandardCharsets.UTF_8);
        for (String key : this.keys) {
            String quoted = Pattern.quote(key);
            // "password": followed by a string (closed or not), or by anything up to the next separator
            looseJson.add(Pattern.compile("([\"']" + quoted + "[\"']\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"?|[^\\s,}\\]]+)",
                    Pattern.CASE_INSENSITIVE));
            looseForm.add(Pattern.compile("(?<![\\w%.-])(" + quoted + "=)([^&\\s]*)", Pattern.CASE_INSENSITIVE));
            // a multipart part; the closing boundary may be missing when the body was cut
            multipart.add(Pattern.compile(
                    "(name=\"" + quoted + "\"[^\\r\\n]*\\r?\\n(?:[^\\r\\n]+\\r?\\n)*\\r?\\n)(.*?)(\\r?\\n--|\\z)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL));
        }
    }

    /**
     * @param body the body, or its beginning
     * @param complete {@code body} is the whole body
     * @param maxBytes longest text to return, measured in UTF-8 bytes
     */
    public MaskedBody maskBody(byte[] body, boolean complete, String contentType, String contentEncoding,
            long maxBytes) {
        if (body.length == 0) {
            return new MaskedBody("", "utf-8", false);
        }
        byte[] bytes = body;
        String note = "";
        String coding = contentEncoding == null ? "" : contentEncoding.trim().toLowerCase(Locale.ROOT);
        if (!coding.isEmpty() && !coding.equals("identity")) {
            Unpacked unpacked = unpack(body, coding, maxBytes);
            if (unpacked == null) {
                // Unreadable here, but anyone with the log could unpack it, so the bytes are not written.
                return new MaskedBody("", "omitted (" + coding + ", " + body.length + " bytes)", false);
            }
            bytes = unpacked.bytes();
            complete = complete && unpacked.complete();
            note = " (unpacked from " + coding + ")";
        }
        Charset charset = charset(contentType);
        if (!charset.equals(StandardCharsets.UTF_8) && !charset.equals(StandardCharsets.US_ASCII)) {
            bytes = new String(bytes, charset).getBytes(StandardCharsets.UTF_8);
            note += " (converted from " + charset.name() + ")";
        }

        if (complete) {
            Optional<JsonDocument> json = JsonDocument.parse(bytes);
            if (json.isPresent()) {
                return cut(new String(maskMembers(bytes, json.get()), StandardCharsets.UTF_8), "utf-8" + note, maxBytes);
            }
        }
        if (isForm(contentType)) {
            Optional<String> form = decodeUtf8(bytes, !complete);
            if (form.isPresent()) {
                return cut(maskPairs(form.get()), "utf-8" + note, maxBytes);
            }
        }
        // Not one valid JSON text: cut, broken, or not JSON at all. Mask what still reads as JSON members,
        // then search the rest by pattern.
        bytes = maskMembers(bytes, JsonDocument.parsePrefix(bytes));
        Optional<String> text = decodeUtf8(bytes, !complete);
        if (text.isPresent()) {
            return cut(maskLoosely(text.get()), "utf-8" + note, maxBytes);
        }
        // Binary. ISO-8859-1 maps every byte to one character and back, so the patterns can run over it.
        byte[] masked = maskLoosely(new String(bytes, StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1);
        boolean truncated = masked.length > maxBytes;
        if (truncated) {
            masked = Arrays.copyOf(masked, (int) maxBytes);
        }
        return new MaskedBody(Base64.getEncoder().encodeToString(masked), "base64" + note, truncated);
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

    /** Header lines as {@code Name: value}. A secret header keeps its name and, for credentials, its scheme. */
    public List<String> maskHeaders(List<HeaderLine> headers) {
        List<String> lines = new ArrayList<>(headers.size());
        for (HeaderLine header : headers) {
            String name = header.name().toLowerCase(Locale.ROOT);
            String value = header.value();
            if (keys.contains(name) || headerNames.contains(name)) {
                int space = value.indexOf(' ');
                boolean credentials = name.endsWith("authorization") && space > 0;
                value = credentials ? value.substring(0, space + 1) + maskValue : maskValue;
            }
            lines.add(header.name() + ": " + value);
        }
        return lines;
    }

    private byte[] maskMembers(byte[] body, JsonDocument document) {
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

    private static MaskedBody cut(String text, String encoding, long maxBytes) {
        if (text.length() <= maxBytes / 4) {
            return new MaskedBody(text, encoding, false); // cannot exceed the limit even at four bytes a character
        }
        long bytes = 0;
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            int size = codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            if (bytes + size > maxBytes) {
                return new MaskedBody(text.substring(0, index), encoding, true);
            }
            bytes += size;
            index += Character.charCount(codePoint);
        }
        return new MaskedBody(text, encoding, false);
    }

    private record Unpacked(byte[] bytes, boolean complete) {
    }

    /** Unpacks gzip or deflate for the log. Returns {@code null} for a coding this JVM cannot read. */
    private static Unpacked unpack(byte[] body, String coding, long maxBytes) {
        long limit = Math.max(maxBytes, 64 * 1024) * 4;
        if (coding.equals("gzip") || coding.equals("x-gzip")) {
            return inflate(body, limit, true, false);
        }
        if (coding.equals("deflate")) {
            Unpacked zlib = inflate(body, limit, false, false);
            return zlib != null ? zlib : inflate(body, limit, false, true);
        }
        return null;
    }

    private static Unpacked inflate(byte[] body, long limit, boolean gzip, boolean raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean complete = true;
        try (InputStream in = gzip ? new GZIPInputStream(new ByteArrayInputStream(body))
                : new InflaterInputStream(new ByteArrayInputStream(body), new Inflater(raw))) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > limit) {
                    complete = false;
                    break;
                }
            }
        }
        catch (IOException ex) {
            complete = false; // the compressed bytes were cut; keep what could be read
        }
        return out.size() == 0 ? null : new Unpacked(out.toByteArray(), complete);
    }

    private static Charset charset(String contentType) {
        if (contentType != null) {
            Matcher matcher = CHARSET.matcher(contentType);
            if (matcher.find()) {
                try {
                    return Charset.forName(matcher.group(1));
                }
                catch (IllegalArgumentException ex) {
                    // unknown name: read the body as UTF-8
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static boolean isForm(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            return MediaType.APPLICATION_FORM_URLENCODED.includes(MediaType.parseMediaType(contentType));
        }
        catch (InvalidMediaTypeException ex) {
            return false;
        }
    }

    private static String decode(String encoded) {
        try {
            return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException ex) {
            return encoded;
        }
    }

    /**
     * Strict UTF-8. With {@code cutAtEnd}, up to three bytes of a character that the cut split are dropped first;
     * without that, a body cut inside a character would not decode and would be logged as Base64.
     */
    private static Optional<String> decodeUtf8(byte[] bytes, boolean cutAtEnd) {
        int length = bytes.length;
        if (cutAtEnd) {
            int back = 0;
            while (back < 3 && length - back > 0 && (bytes[length - 1 - back] & 0xc0) == 0x80) {
                back++;
            }
            if (length - back > 0) {
                int lead = bytes[length - 1 - back] & 0xff;
                int expected = lead >= 0xf0 ? 4 : lead >= 0xe0 ? 3 : lead >= 0xc0 ? 2 : 1;
                if (expected > back + 1) {
                    length -= back + 1;
                }
            }
        }
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, length))
                    .toString());
        }
        catch (CharacterCodingException ex) {
            return Optional.empty();
        }
    }

    private static Set<String> lowerCase(List<String> names) {
        return names.stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }
}
