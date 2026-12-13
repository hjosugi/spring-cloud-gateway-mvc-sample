package io.github.hjosugi.gateway.support;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * HTTP/1.1 over plain sockets for tests. No HTTP library sits between the test and the wire, so the test decides
 * every byte it sends and sees every byte that comes back.
 */
public final class RawHttp {

    /** Connection-level fields. An intermediary sets them per hop, so they are not part of the forwarded message. */
    private static final Set<String> HOP_BY_HOP = Set.of("connection", "keep-alive", "proxy-connection",
            "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade");

    private RawHttp() {
    }

    /**
     * @param startLine request line or status line
     * @param headers header lines in arrival order, as name and value
     * @param body content with any chunk framing removed
     */
    public record Message(String startLine, List<String[]> headers, byte[] body) {

        public String header(String name) {
            for (String[] header : headers) {
                if (header[0].equalsIgnoreCase(name)) {
                    return header[1];
                }
            }
            return null;
        }

        public List<String> headerValues(String name) {
            List<String> values = new ArrayList<>();
            for (String[] header : headers) {
                if (header[0].equalsIgnoreCase(name)) {
                    values.add(header[1]);
                }
            }
            return values;
        }

        public int status() {
            return Integer.parseInt(startLine.split(" ")[1]);
        }

        /** Header lines that belong to the message, in arrival order and spelled as received. */
        public List<String> endToEndLines() {
            Set<String> excluded = new java.util.HashSet<>(HOP_BY_HOP);
            for (String connection : headerValues("Connection")) {
                for (String option : connection.split(",")) {
                    excluded.add(option.trim().toLowerCase(Locale.ROOT));
                }
            }
            List<String> lines = new ArrayList<>();
            for (String[] header : headers) {
                if (!excluded.contains(header[0].toLowerCase(Locale.ROOT))) {
                    lines.add(header[0] + ": " + header[1]);
                }
            }
            return lines;
        }

        /**
         * Everything of the message that an intermediary has to leave alone: the start line, the end-to-end
         * header lines in their order and spelling, and the content bytes. Connection-level fields are left
         * out; each hop sets its own (RFC 9110 section 7.6.1).
         */
        public String canonical() {
            StringBuilder canonical = new StringBuilder(startLine).append('\n');
            endToEndLines().forEach(line -> canonical.append(line).append('\n'));
            canonical.append("body: ").append(body.length).append(" bytes, sha256 ").append(sha256(body)).append('\n');
            canonical.append(new String(body, StandardCharsets.ISO_8859_1));
            return canonical.toString();
        }
    }

    /** Sends {@code request} and returns everything the server sends until it closes the connection. */
    public static byte[] exchange(int port, byte[] request) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(20000);
            // Written on the side: a server may answer and close before it has read a large request.
            Thread writer = new Thread(() -> {
                try {
                    OutputStream out = socket.getOutputStream();
                    out.write(request);
                    out.flush();
                }
                catch (IOException ex) {
                    // the server stopped reading; its answer is still read below
                }
            }, "raw-http-writer");
            writer.setDaemon(true);
            writer.start();
            try {
                return socket.getInputStream().readAllBytes();
            }
            finally {
                writer.interrupt();
            }
        }
    }

    public static Message parseResponse(byte[] raw, boolean toHeadRequest) throws IOException {
        java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(raw);
        Message head = readHead(in);
        int status = head.status();
        byte[] body;
        if (toHeadRequest || status == 204 || status == 304 || status / 100 == 1) {
            body = new byte[0];
        }
        else if (isChunked(head)) {
            body = readChunked(in, null);
        }
        else if (head.header("Content-Length") != null) {
            body = in.readNBytes(Integer.parseInt(head.header("Content-Length").trim()));
        }
        else {
            body = in.readAllBytes();
        }
        return new Message(head.startLine(), head.headers(), body);
    }

    /** Decides the answer to a request that waits for 100 Continue, from its head alone. */
    public interface ExpectHandler {

        byte[] answer(Message head);
    }

    /**
     * Reads one request from a connection. {@code wire}, when given, receives the bytes exactly as read. A
     * request that announces {@code Expect: 100-continue} is returned without its body, as a server that
     * decides from the head would see it.
     */
    public static Message readRequest(InputStream in, ByteArrayOutputStream wire, ExpectHandler expect)
            throws IOException {
        InputStream source = wire == null ? in : new InputStream() {
            @Override
            public int read() throws IOException {
                int b = in.read();
                if (b >= 0) {
                    wire.write(b);
                }
                return b;
            }
        };
        Message head = readHead(source);
        byte[] body;
        if (expect != null && head.header("Expect") != null) {
            body = new byte[0];
        }
        else if (isChunked(head)) {
            body = readChunked(source, null);
        }
        else if (head.header("Content-Length") != null) {
            body = readExactly(source, Integer.parseInt(head.header("Content-Length").trim()));
        }
        else {
            body = new byte[0];
        }
        return new Message(head.startLine(), head.headers(), body);
    }

    private static Message readHead(InputStream in) throws IOException {
        String startLine = readLine(in);
        if (startLine == null) {
            throw new EOFException("connection closed before a message started");
        }
        List<String[]> headers = new ArrayList<>();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            headers.add(new String[] { line.substring(0, colon), line.substring(colon + 1).trim() });
        }
        return new Message(startLine, headers, new byte[0]);
    }

    private static boolean isChunked(Message head) {
        String transferEncoding = head.header("Transfer-Encoding");
        return transferEncoding != null && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked");
    }

    private static byte[] readChunked(InputStream in, Object unused) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) {
                throw new EOFException("chunked body ended early");
            }
            int size = Integer.parseInt(sizeLine.split(";")[0].trim(), 16);
            if (size == 0) {
                while (true) {
                    String trailer = readLine(in);
                    if (trailer == null || trailer.isEmpty()) {
                        return body.toByteArray();
                    }
                }
            }
            body.write(readExactly(in, size));
            readLine(in);
        }
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) {
            throw new EOFException("expected " + length + " bytes, got " + bytes.length);
        }
        return bytes;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            line.write(b);
        }
        return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            joined.writeBytes(part);
        }
        return joined.toByteArray();
    }
}
