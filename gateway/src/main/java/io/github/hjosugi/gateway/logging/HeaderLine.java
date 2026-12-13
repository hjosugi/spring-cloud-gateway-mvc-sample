package io.github.hjosugi.gateway.logging;

/** One header line of a message, with the name spelled as it was received. */
public record HeaderLine(String name, String value) {

    public boolean is(String headerName) {
        return name.equalsIgnoreCase(headerName);
    }

    /** The value of the first line called {@code headerName}, or {@code null}. */
    public static String first(Iterable<HeaderLine> lines, String headerName) {
        for (HeaderLine line : lines) {
            if (line.is(headerName)) {
                return line.value();
            }
        }
        return null;
    }
}
