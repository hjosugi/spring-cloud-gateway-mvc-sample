package io.github.hjosugi.gateway.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;

class SecretMaskerTest {

    private static final long NO_LIMIT = 1024 * 1024;

    private final SecretMasker masker = new SecretMasker(List.of("password"),
            List.of("Authorization", "Proxy-Authorization", "Cookie", "Set-Cookie"), "****");

    private String mask(String body, String contentType) {
        return masker.maskBody(body.getBytes(StandardCharsets.UTF_8), true, contentType, null, NO_LIMIT).text();
    }

    @Test
    void masksTheValueAndKeepsEveryOtherByteOfAJsonBody() {
        assertThat(mask("{ \"username\" : \"alice\",\n  \"password\" : \"wonderland-1865\", \"n\": 1.0 }", "application/json"))
                .isEqualTo("{ \"username\" : \"alice\",\n  \"password\" : \"****\", \"n\": 1.0 }");
    }

    @Test
    void masksAtAnyDepthAndWhateverTheValueIs() {
        assertThat(mask("{\"a\":{\"password\":\"x\"},\"b\":[{\"password\":123},{\"password\":null}],\"password\":{\"old\":\"y\"}}",
                "application/json"))
                .isEqualTo("{\"a\":{\"password\":\"****\"},\"b\":[{\"password\":\"****\"},{\"password\":\"****\"}],\"password\":\"****\"}");
    }

    @Test
    void matchesTheNameWithoutRegardToCaseOrEscapes() {
        assertThat(mask("{\"Password\":\"x\",\"PASSWORD\":\"y\",\"pass\\u0077ord\":\"z\"}", "application/json"))
                .isEqualTo("{\"Password\":\"****\",\"PASSWORD\":\"****\",\"pass\\u0077ord\":\"****\"}");
    }

    @Test
    void leavesOtherFieldsAndValuesThatContainTheWord() {
        String body = "{\"hint\":\"my password is secret\",\"passwordHint\":\"pet\"}";
        assertThat(mask(body, "application/json")).isEqualTo(body);
    }

    @Test
    void masksJsonEvenWhenTheContentTypeSaysOtherwise() {
        assertThat(mask("{\"password\":\"x\"}", "text/plain")).isEqualTo("{\"password\":\"****\"}");
        assertThat(mask("{\"password\":\"x\"}", null)).isEqualTo("{\"password\":\"****\"}");
    }

    @Test
    void masksFormBodies() {
        assertThat(mask("username=alice&password=wonder%20land&x=1", "application/x-www-form-urlencoded"))
                .isEqualTo("username=alice&password=****&x=1");
        assertThat(mask("pass%77ord=secret&x=password", "application/x-www-form-urlencoded; charset=UTF-8"))
                .isEqualTo("pass%77ord=****&x=password");
    }

    @Test
    void masksQueryStrings() {
        assertThat(masker.maskPairs("a=1&password=secret&password=again&b")).isEqualTo("a=1&password=****&password=****&b");
        assertThat(masker.maskPairs("oldpassword=keep")).isEqualTo("oldpassword=keep");
        assertThat(masker.maskPairs("")).isEmpty();
    }

    @Test
    void masksMultipartFieldsEvenWithoutTheClosingBoundary() {
        String body = "--b\r\nContent-Disposition: form-data; name=\"username\"\r\n\r\nalice\r\n"
                + "--b\r\nContent-Disposition: form-data; name=\"password\"\r\n\r\nwonderland-1865\r\n--b--\r\n";
        assertThat(mask(body, "multipart/form-data; boundary=b")).doesNotContain("wonderland-1865").contains("alice");
        String cut = body.substring(0, body.indexOf("wonderland-1865") + 9);
        assertThat(masker.maskBody(cut.getBytes(StandardCharsets.UTF_8), false, "multipart/form-data; boundary=b", null, NO_LIMIT).text())
                .doesNotContain("wonderlan");
    }

    @Test
    void aBodyIsMaskedBeforeItIsCutToTheLogLimit() {
        // The limit falls inside a three-byte character that follows the secret.
        String body = "{\"password\":\"wonderland-1865\",\"note\":\"" + "あ".repeat(50) + "\"}";
        for (int limit = 12; limit < 80; limit++) {
            SecretMasker.MaskedBody masked = masker.maskBody(body.getBytes(StandardCharsets.UTF_8), true,
                    "application/json", null, limit);
            assertThat(masked.encoding()).as("limit %d", limit).isEqualTo("utf-8");
            assertThat(masked.text()).as("limit %d", limit).doesNotContain("wonderland").doesNotContain("�");
            assertThat(masked.text().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(limit);
            assertThat(masked.truncated()).isTrue();
        }
    }

    @Test
    void aBodyThatArrivesAlreadyCutIsStillMasked() {
        byte[] whole = ("{\"note\":\"" + "あ".repeat(20) + "\",\"user\":{\"password\": { \"raw\": \"wonderland-1865\", \"n\": [1, 2]}}}")
                .getBytes(StandardCharsets.UTF_8);
        for (int length = 1; length < whole.length; length++) {
            SecretMasker.MaskedBody masked = masker.maskBody(Arrays.copyOf(whole, length), false, "application/json", null, NO_LIMIT);
            assertThat(masked.encoding()).as("cut at %d", length).isEqualTo("utf-8");
            assertThat(masked.text()).as("cut at %d", length).doesNotContain("wonder").doesNotContain("raw");
        }
    }

    @Test
    void brokenJsonIsMaskedByPattern() {
        assertThat(mask("{\"username\":\"alice\",\"password\":\"wonderland-1865\"", "application/json"))
                .isEqualTo("{\"username\":\"alice\",\"password\":\"****\"");
        assertThat(mask("{'password': 'x y', \"password\": 12345}", "application/json")).doesNotContain("12345");
        assertThat(mask("garbage {\"password\":\"wonderland-1865\"} more", "text/plain")).doesNotContain("wonderland");
    }

    @Test
    void aCompressedBodyIsUnpackedSoThatTheSecretInsideIsFound() throws IOException {
        byte[] json = "{\"username\":\"alice\",\"password\":\"wonderland-1865\"}".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
            out.write(json);
        }
        ByteArrayOutputStream deflate = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(deflate)) {
            out.write(json);
        }
        SecretMasker.MaskedBody fromGzip = masker.maskBody(gzip.toByteArray(), true, "application/json", "gzip", NO_LIMIT);
        assertThat(fromGzip.text()).isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
        assertThat(fromGzip.encoding()).isEqualTo("utf-8 (unpacked from gzip)");
        assertThat(masker.maskBody(deflate.toByteArray(), true, "application/json", "deflate", NO_LIMIT).text())
                .isEqualTo("{\"username\":\"alice\",\"password\":\"****\"}");
    }

    @Test
    void aBodyInACodingThatCannotBeReadIsLeftOut() {
        SecretMasker.MaskedBody masked = masker.maskBody(new byte[] { 1, 2, 3 }, true, "application/json", "br", NO_LIMIT);
        assertThat(masked.text()).isEmpty();
        assertThat(masked.encoding()).isEqualTo("omitted (br, 3 bytes)");
    }

    @Test
    void aBodyInAnotherCharsetIsReadInThatCharset() {
        byte[] utf16 = "{\"password\":\"wonderland-1865\"}".getBytes(StandardCharsets.UTF_16LE);
        SecretMasker.MaskedBody masked = masker.maskBody(utf16, true, "application/json; charset=UTF-16LE", null, NO_LIMIT);
        assertThat(masked.text()).isEqualTo("{\"password\":\"****\"}");
    }

    @Test
    void binaryIsSearchedBeforeItIsWrittenAsBase64() {
        byte[] binary = concat(new byte[] { (byte) 0xff, 0x00 }, "password=wonderland-1865&x=1".getBytes(StandardCharsets.UTF_8),
                new byte[] { (byte) 0xfe });
        SecretMasker.MaskedBody masked = masker.maskBody(binary, true, "application/octet-stream", null, NO_LIMIT);
        assertThat(masked.encoding()).isEqualTo("base64");
        assertThat(new String(Base64.getDecoder().decode(masked.text()), StandardCharsets.ISO_8859_1))
                .contains("password=****&x=1").doesNotContain("wonderland");
    }

    @Test
    void masksSecretHeadersAndKeepsTheCredentialScheme() {
        assertThat(masker.maskHeaders(List.of(new HeaderLine("Authorization", "Basic YWxpY2U6d29uZGVybGFuZA=="),
                new HeaderLine("authorization", "Bearer abc.def"), new HeaderLine("Cookie", "session=abc; theme=dark"),
                new HeaderLine("Set-Cookie", "session=abc; Path=/"), new HeaderLine("Password", "wonderland-1865"),
                new HeaderLine("X-Other", "kept"))))
                .containsExactly("Authorization: Basic ****", "authorization: Bearer ****", "Cookie: ****",
                        "Set-Cookie: ****", "Password: ****", "X-Other: kept");
    }

    @Test
    void theMaskValueIsWrittenAsAJsonString() {
        SecretMasker quoted = new SecretMasker(List.of("password"), List.of(), "<\"hidden\">");
        assertThat(quoted.maskBody("{\"password\":1}".getBytes(StandardCharsets.UTF_8), true, "application/json", null, NO_LIMIT).text())
                .isEqualTo("{\"password\":\"<\\\"hidden\\\">\"}");
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            joined.writeBytes(part);
        }
        return joined.toByteArray();
    }
}
