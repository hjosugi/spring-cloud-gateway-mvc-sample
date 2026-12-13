package io.github.hjosugi.gateway.wiretap;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;

import io.github.hjosugi.gateway.logging.Hop;

import org.apache.tomcat.util.net.NioChannel;
import org.apache.tomcat.util.net.NioEndpoint.NioSocketWrapper;
import org.apache.tomcat.util.net.SocketBufferHandler;

/**
 * Tomcat's handle on one client connection, reporting every byte it reads from the socket and writes to it.
 * This is the lowest point in Tomcat that sees the bytes, below HTTP parsing and chunk encoding.
 */
final class WiretapNioChannel extends NioChannel {

    private final WiretapNioEndpoint endpoint;

    private String connection = "";

    WiretapNioChannel(SocketBufferHandler bufferHandler, WiretapNioEndpoint endpoint) {
        super(bufferHandler);
        this.endpoint = endpoint;
    }

    @Override
    public void reset(SocketChannel channel, NioSocketWrapper socketWrapper) throws IOException {
        super.reset(channel, socketWrapper);
        this.connection = "L:" + channel.getLocalAddress() + " - R:" + channel.getRemoteAddress();
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        int position = dst.position();
        int read = super.read(dst);
        report(Hop.CLIENT_TO_GATEWAY, dst, position, read);
        return read;
    }

    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        int[] positions = positions(dsts, offset, length);
        long read = super.read(dsts, offset, length);
        report(Hop.CLIENT_TO_GATEWAY, dsts, offset, positions);
        return read;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        int position = src.position();
        int written = super.write(src);
        report(Hop.GATEWAY_TO_CLIENT, src, position, written);
        return written;
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        int[] positions = positions(srcs, offset, length);
        long written = super.write(srcs, offset, length);
        report(Hop.GATEWAY_TO_CLIENT, srcs, offset, positions);
        return written;
    }

    private static int[] positions(ByteBuffer[] buffers, int offset, int length) {
        int[] positions = new int[length];
        for (int i = 0; i < length; i++) {
            positions[i] = buffers[offset + i].position();
        }
        return positions;
    }

    private void report(Hop hop, ByteBuffer[] buffers, int offset, int[] positionsBefore) {
        for (int i = 0; i < positionsBefore.length; i++) {
            ByteBuffer buffer = buffers[offset + i];
            report(hop, buffer, positionsBefore[i], buffer.position() - positionsBefore[i]);
        }
    }

    private void report(Hop hop, ByteBuffer buffer, int position, int length) {
        Wiretap wiretap = endpoint.wiretap();
        if (wiretap != null) {
            wiretap.bytes(hop, connection, buffer, position, length);
        }
    }
}
