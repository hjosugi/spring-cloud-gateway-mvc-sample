package io.github.hjosugi.gateway.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Stands in for sample-api at socket level. It keeps the exact bytes of every request it receives and answers with
 * exactly the bytes a test scripts, so a test can compare what arrived directly with what arrived through the
 * gateway.
 */
public final class StubUpstream implements AutoCloseable {

    /**
     * @param wire the request bytes exactly as they arrived
     * @param message the same request parsed
     */
    public record Received(byte[] wire, RawHttp.Message message) {
    }

    private final ServerSocket server;

    private final List<Received> received = new CopyOnWriteArrayList<>();

    private final List<byte[]> sent = new CopyOnWriteArrayList<>();

    private volatile Function<RawHttp.Message, byte[]> responder = request -> response("200", "", new byte[0]);

    /** A request with Expect: 100-continue gets the scripted response at once; its body is never read. */
    private final RawHttp.ExpectHandler expectHandler = head -> responder.apply(head);

    public StubUpstream() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        daemon("stub-upstream-accept", this::accept);
    }

    public int port() {
        return server.getLocalPort();
    }

    public void respondWith(Function<RawHttp.Message, byte[]> responder) {
        this.responder = responder;
    }

    public void clear() {
        received.clear();
        sent.clear();
    }

    /** The single request received since the last {@link #clear()}. */
    public Received onlyRequest() {
        if (received.size() != 1) {
            throw new AssertionError("expected exactly one upstream request, got " + received.size());
        }
        return received.get(0);
    }

    public List<Received> requests() {
        return List.copyOf(received);
    }

    /** The response bytes written since the last {@link #clear()}, one entry per response. */
    public List<byte[]> responses() {
        return List.copyOf(sent);
    }

    /** A response with a Tomcat-style status line (no reason phrase), a Date header and a Content-Length. */
    public static byte[] response(String status, String headerLines, byte[] body) {
        String head = "HTTP/1.1 " + status + " \r\n" + headerLines + "Content-Length: " + body.length + "\r\n"
                + "Date: Sun, 13 Dec 2026 00:00:00 GMT\r\n\r\n";
        return RawHttp.concat(head.getBytes(StandardCharsets.ISO_8859_1), body);
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                daemon("stub-upstream-connection", () -> serve(socket));
            }
            catch (IOException ex) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(30000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            while (true) {
                ByteArrayOutputStream wire = new ByteArrayOutputStream();
                RawHttp.Message request = RawHttp.readRequest(in, wire, expectHandler);
                received.add(new Received(wire.toByteArray(), request));
                boolean expectation = request.header("Expect") != null;
                byte[] response = responder.apply(request);
                if (request.startLine().startsWith("HEAD ")) {
                    response = headOnly(response); // a response to HEAD never has a body
                }
                sent.add(response);
                out.write(response);
                out.flush();
                String head = new String(response, 0, Math.min(response.length, 4096), StandardCharsets.ISO_8859_1)
                        .toLowerCase(java.util.Locale.ROOT);
                int headEnd = head.indexOf("\r\n\r\n");
                String headers = headEnd < 0 ? head : head.substring(0, headEnd);
                boolean delimitedByClose = !headers.contains("content-length:") && !headers.contains("chunked")
                        && !head.startsWith("http/1.1 204") && !head.startsWith("http/1.1 304");
                boolean closeRequested = "close".equalsIgnoreCase(request.header("Connection"))
                        || headers.contains("connection: close");
                if (delimitedByClose || closeRequested || expectation) {
                    return;
                }
            }
        }
        catch (IOException ex) {
            // the peer closed the connection; nothing more to serve
        }
    }

    private static void daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static byte[] headOnly(byte[] response) {
        for (int i = 0; i + 3 < response.length; i++) {
            if (response[i] == '\r' && response[i + 1] == '\n' && response[i + 2] == '\r' && response[i + 3] == '\n') {
                return java.util.Arrays.copyOf(response, i + 4);
            }
        }
        return response;
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
