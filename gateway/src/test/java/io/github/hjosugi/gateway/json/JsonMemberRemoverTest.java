package io.github.hjosugi.gateway.json;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class JsonMemberRemoverTest {

    private static String remove(String json) {
        return new String(JsonMemberRemover.removeFromRoot(json.getBytes(StandardCharsets.UTF_8), "additional"),
                StandardCharsets.UTF_8);
    }

    /** Each pair is the body the old client sends and the same body after the new client added the member. */
    static Stream<Arguments> oldAndNewBodies() {
        return Stream.of(
                Arguments.of("{\"a\":1}", "{\"a\":1,\"additional\":\"aB3dE5fG7h\"}"),
                Arguments.of("{\"a\":1}", "{\"additional\":\"aB3dE5fG7h\",\"a\":1}"),
                Arguments.of("{\"a\":1,\"b\":2}", "{\"a\":1,\"additional\":\"aB3dE5fG7h\",\"b\":2}"),
                Arguments.of("{}", "{\"additional\":\"aB3dE5fG7h\"}"),
                Arguments.of("{\"a\": 1, \"b\": 2}", "{\"a\": 1, \"b\": 2, \"additional\": \"aB3dE5fG7h\"}"),
                Arguments.of("{\"a\": 1, \"b\": 2}", "{\"additional\": \"aB3dE5fG7h\", \"a\": 1, \"b\": 2}"),
                Arguments.of("{\"a\": 1, \"b\": 2}", "{\"a\": 1, \"additional\": \"aB3dE5fG7h\", \"b\": 2}"),
                Arguments.of("{\n  \"a\": 1,\n  \"b\": 2\n}", "{\n  \"a\": 1,\n  \"b\": 2,\n  \"additional\": \"aB3dE5fG7h\"\n}"),
                Arguments.of("{\n  \"a\": 1,\n  \"b\": 2\n}", "{\n  \"additional\": \"aB3dE5fG7h\",\n  \"a\": 1,\n  \"b\": 2\n}"),
                Arguments.of("{\n  \"a\": 1,\n  \"b\": 2\n}", "{\n  \"a\": 1,\n  \"additional\": \"aB3dE5fG7h\",\n  \"b\": 2\n}"),
                Arguments.of("{\r\n\t\"a\" : 1\r\n}", "{\r\n\t\"a\" : 1,\r\n\t\"additional\" : \"aB3dE5fG7h\"\r\n}"),
                // number formats, escapes and spacing that a parse-and-rewrite would normalise
                Arguments.of("{\"n\":1.0,\"e\":1E+3,\"z\":-0,\"u\":\"\\u3042\\/\",\"s\":\"あ\"  ,\"t\":[ 1 , 2 ]}",
                        "{\"n\":1.0,\"e\":1E+3,\"z\":-0,\"u\":\"\\u3042\\/\",\"s\":\"あ\"  ,\"t\":[ 1 , 2 ],\"additional\":\"aB3dE5fG7h\"}"),
                // duplicate keys survive, in order
                Arguments.of("{\"a\":1,\"a\":2}", "{\"a\":1,\"additional\":\"x\",\"a\":2}"),
                // the member may hold any JSON value
                Arguments.of("{\"a\":1}", "{\"a\":1,\"additional\":{\"x\":[1,{\"y\":\"}\"}]}}"),
                Arguments.of("{\"a\":1}", "{\"a\":1,\"additional\":null}"),
                Arguments.of("{\"a\":1}", "{\"additional\":\"x\",\"a\":1,\"additional\":\"y\"}"),
                Arguments.of("{}", "{\"additional\":\"x\",\"additional\":\"y\"}"),
                // an escaped spelling of the same name is the same member
                Arguments.of("{\"a\":1}", "{\"a\":1,\"addit\\u0069onal\":\"x\"}"));
    }

    @ParameterizedTest
    @MethodSource("oldAndNewBodies")
    void removingTheMemberRestoresTheBodyOfTheOldClient(String oldBody, String newBody) {
        assertThat(remove(newBody)).isEqualTo(oldBody);
    }

    @ParameterizedTest
    @MethodSource("oldAndNewBodies")
    void aBodyWithoutTheMemberIsReturnedAsIs(String oldBody, String newBody) {
        byte[] bytes = oldBody.getBytes(StandardCharsets.UTF_8);
        assertThat(JsonMemberRemover.removeFromRoot(bytes, "additional")).isSameAs(bytes);
    }

    @Test
    void membersWithTheSameNameInsideNestedValuesStay() {
        String body = "{\"profile\":{\"additional\":\"keep\"},\"items\":[{\"additional\":1}]}";
        assertThat(remove(body)).isEqualTo(body);
        assertThat(remove("{\"profile\":{\"additional\":\"keep\"},\"additional\":\"drop\"}"))
                .isEqualTo("{\"profile\":{\"additional\":\"keep\"}}");
    }

    @Test
    void theNameIsMatchedExactly() {
        String body = "{\"Additional\":1,\"additional2\":2,\"x-additional\":3}";
        assertThat(remove(body)).isEqualTo(body);
    }

    @Test
    void aStringThatLooksLikeTheMemberIsNotTouched() {
        String body = "{\"note\":\",\\\"additional\\\":\\\"x\\\"\"}";
        assertThat(remove(body)).isEqualTo(body);
    }

    @Test
    void aRootThatIsNotAnObjectIsLeftAlone() {
        assertThat(remove("[{\"additional\":1}]")).isEqualTo("[{\"additional\":1}]");
        assertThat(remove("\"additional\"")).isEqualTo("\"additional\"");
    }

    @ParameterizedTest
    @MethodSource("invalidJson")
    void invalidJsonIsLeftAlone(String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        assertThat(JsonMemberRemover.removeFromRoot(bytes, "additional")).isSameAs(bytes);
    }

    static Stream<String> invalidJson() {
        return Stream.of("", "   ", "{", "{\"additional\":\"x\"", "{\"additional\":\"x\",}", "{'additional':'x'}",
                "{\"additional\":01}", "{\"additional\":1.}", "{\"additional\":tru}", "{\"additional\":\"x\"} trailing",
                "{\"additional\":\"bad\\escape\"}", "{\"additional\":\"line\nbreak\"}", "{additional:1}",
                "{\"a\":1 \"additional\":2}", "{\"additional\":\"\\u12g4\"}");
    }

    @Test
    void aByteOrderMarkBeforeTheTextIsKept() {
        byte[] bom = { (byte) 0xef, (byte) 0xbb, (byte) 0xbf };
        byte[] body = concat(bom, "{\"a\":1,\"additional\":\"x\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(JsonMemberRemover.removeFromRoot(body, "additional"))
                .isEqualTo(concat(bom, "{\"a\":1}".getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] joined = new byte[a.length + b.length];
        System.arraycopy(a, 0, joined, 0, a.length);
        System.arraycopy(b, 0, joined, a.length, b.length);
        return joined;
    }
}
