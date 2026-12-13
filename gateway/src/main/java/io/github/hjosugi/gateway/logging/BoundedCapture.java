package io.github.hjosugi.gateway.logging;

import java.io.ByteArrayOutputStream;

/** Collects bytes for the log up to a limit and counts all of them. */
public final class BoundedCapture {

    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();

    private final long limit;

    private long total;

    public BoundedCapture(long limit) {
        this.limit = limit;
    }

    public void write(int b) {
        if (total++ < limit) {
            kept.write(b);
        }
    }

    public void write(byte[] bytes, int offset, int length) {
        long room = limit - total;
        if (room > 0) {
            kept.write(bytes, offset, (int) Math.min(room, length));
        }
        total += length;
    }

    public byte[] bytes() {
        return kept.toByteArray();
    }

    public long total() {
        return total;
    }
}
