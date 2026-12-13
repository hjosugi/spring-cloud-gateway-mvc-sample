package io.github.hjosugi.gateway.wiretap;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

import io.github.hjosugi.gateway.logging.Hop;

/** The socket to the upstream, reporting every byte written to it and read from it. */
public final class WiretapSocket extends Socket {

    private final Wiretap wiretap;

    private InputStream in;

    private OutputStream out;

    public WiretapSocket(Wiretap wiretap) {
        this.wiretap = wiretap;
    }

    @Override
    public synchronized InputStream getInputStream() throws IOException {
        if (in == null) {
            in = new FilterInputStream(super.getInputStream()) {
                @Override
                public int read() throws IOException {
                    int b = super.read();
                    if (b >= 0) {
                        wiretap.bytes(Hop.UPSTREAM_TO_GATEWAY, connection(), new byte[] { (byte) b }, 0, 1);
                    }
                    return b;
                }

                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    int read = super.read(buffer, offset, length);
                    wiretap.bytes(Hop.UPSTREAM_TO_GATEWAY, connection(), buffer, offset, read);
                    return read;
                }
            };
        }
        return in;
    }

    @Override
    public synchronized OutputStream getOutputStream() throws IOException {
        if (out == null) {
            out = new FilterOutputStream(super.getOutputStream()) {
                @Override
                public void write(int b) throws IOException {
                    super.out.write(b);
                    wiretap.bytes(Hop.GATEWAY_TO_UPSTREAM, connection(), new byte[] { (byte) b }, 0, 1);
                }

                @Override
                public void write(byte[] buffer, int offset, int length) throws IOException {
                    super.out.write(buffer, offset, length);
                    wiretap.bytes(Hop.GATEWAY_TO_UPSTREAM, connection(), buffer, offset, length);
                }
            };
        }
        return out;
    }

    private String connection() {
        return "L:" + getLocalSocketAddress() + " - R:" + getRemoteSocketAddress();
    }
}
