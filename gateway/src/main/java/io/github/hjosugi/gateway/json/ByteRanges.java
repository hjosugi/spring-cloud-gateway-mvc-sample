package io.github.hjosugi.gateway.json;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Rewrites a byte array by replacing ranges of it and copying every other byte unchanged. */
public final class ByteRanges {

    private record Range(int start, int end, byte[] replacement) {
    }

    private final List<Range> ranges = new ArrayList<>();

    public void cut(int start, int end) {
        replace(start, end, new byte[0]);
    }

    public void replace(int start, int end, byte[] replacement) {
        ranges.add(new Range(start, end, replacement));
    }

    public boolean isEmpty() {
        return ranges.isEmpty();
    }

    /** Applies the ranges. A range that starts inside an earlier one is merged into it. */
    public byte[] applyTo(byte[] source) {
        ranges.sort(Comparator.comparingInt(Range::start));
        ByteArrayOutputStream out = new ByteArrayOutputStream(source.length);
        int copied = 0;
        for (Range range : ranges) {
            if (range.start() < copied) {
                if (range.end() > copied) {
                    copied = range.end();
                }
                continue;
            }
            out.write(source, copied, range.start() - copied);
            out.writeBytes(range.replacement());
            copied = range.end();
        }
        out.write(source, copied, source.length - copied);
        return out.toByteArray();
    }
}
