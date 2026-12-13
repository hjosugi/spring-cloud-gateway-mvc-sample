package io.github.hjosugi.gateway.support;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Builds the raw requests that the tests send, to sample-api directly and to the gateway. */
public final class GatewayTestSupport {

    private GatewayTestSupport() {
    }

    /**
     * @param requestLine for example {@code POST /api/login HTTP/1.1}
     * @param headerLines extra header lines, each ending in CRLF; Host, the body framing and Connection are added
     * @param body the body, or {@code null} for a request without one
     * @param chunked send the body with chunked transfer encoding and no Content-Length
     */
    public static byte[] request(String requestLine, int port, String headerLines, byte[] body, boolean chunked) {
        StringBuilder head = new StringBuilder(requestLine).append("\r\n")
                .append("Host: 127.0.0.1:").append(port).append("\r\n")
                .append(headerLines);
        ByteArrayOutputStream wireBody = new ByteArrayOutputStream();
        if (body != null && chunked) {
            head.append("Transfer-Encoding: chunked\r\n");
            int half = body.length / 2;
            writeChunk(wireBody, body, 0, half);
            writeChunk(wireBody, body, half, body.length - half);
            wireBody.writeBytes("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        else if (body != null) {
            head.append("Content-Length: ").append(body.length).append("\r\n");
            wireBody.writeBytes(body);
        }
        head.append("Connection: close\r\n\r\n");
        return RawHttp.concat(head.toString().getBytes(StandardCharsets.ISO_8859_1), wireBody.toByteArray());
    }

    private static void writeChunk(ByteArrayOutputStream out, byte[] body, int offset, int length) {
        if (length == 0) {
            return;
        }
        out.writeBytes((Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write(body, offset, length);
        out.writeBytes("\r\n".getBytes(StandardCharsets.ISO_8859_1));
    }
}
