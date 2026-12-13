package io.github.hjosugi.gateway.json;

import java.util.List;
import java.util.Optional;

/**
 * Removes one member from the root object of a JSON text and keeps every other
 * byte.
 *
 * <p>
 * The cut takes the member together with the separator that only it needed, so
 * a body to which a client
 * appended {@code ,"additional":"..."} comes back as the bytes it had before
 * the member was added.
 */
public final class JsonMemberRemover {

    private JsonMemberRemover() {
    }

    /**
     * Returns {@code json} without the root-level members called {@code name}.
     * Returns the same array when
     * {@code json} is not valid JSON, its root is not an object, or it has no such
     * member. Members with that name
     * inside nested objects stay.
     */
    public static byte[] removeFromRoot(byte[] json, String name) {
        Optional<JsonDocument> document = JsonDocument.parse(json);
        if (document.isEmpty()) {
            return json;
        }
        // Get the root-level members of the JSON object
        List<JsonDocument.Member> root = document.get().members().stream().filter(m -> m.depth() == 1).toList();
        ByteRanges cuts = new ByteRanges();
        boolean keptBefore = false;
        for (int i = 0; i < root.size(); i++) {
            JsonDocument.Member member = root.get(i);
            if (!member.name().equals(name)) {
                keptBefore = true;
                continue;
            }
            if (keptBefore) {
                // "a":1 [,"additional":"x"] -> the comma belonged to the removed member
                cuts.cut(member.commaBefore(), member.valueEnd());
            } else if (i + 1 < root.size()) {
                // { ["additional":"x", ]"a":1 -> the following comma and spacing go with it
                cuts.cut(member.nameStart(), root.get(i + 1).nameStart());
            } else {
                // nothing is left in the object
                cuts.cut(member.objectStart() + 1, member.objectEnd());
            }
        }
        return cuts.isEmpty() ? json : cuts.applyTo(json);
    }
}
