package dev.lupa.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {
    @Test
    void whatIsWrittenReadsBackTheSame() {
        Map<String, Object> original = Json.object("name", "Ayla \"A\" \\ \n \u00e7 \u0001", "count", 3L, "ok", true, "none", null,
                "list", List.of(1L, "two", Json.object("deep", List.of())));
        Map<String, Object> back = Json.parseObject(Json.write(original));
        assertEquals(original, back);
    }

    @Test
    void readsOrdinaryJson() {
        Map<String, Object> read = Json.parseObject(" { \"a\" : [1, 2.5, -3e2, \"x\\u0041\"], \"b\": {\"c\": false} } ");
        List<Object> list = Json.list(read, "a");
        assertEquals(4, list.size());
        assertEquals("xA", list.get(3));
        assertEquals(2.5, ((Number) list.get(1)).doubleValue());
        assertEquals(-300.0, ((Number) list.get(2)).doubleValue());
    }

    @Test
    void helpersFallBackWhenAKeyIsMissingOrOfAnotherKind() {
        Map<String, Object> read = Json.parseObject("{\"n\": 7, \"s\": \"text\"}");
        assertEquals(7, Json.number(read, "n", 0));
        assertEquals(9, Json.number(read, "missing", 9));
        assertEquals(9, Json.number(read, "s", 9));
        assertEquals("text", Json.string(read, "s", "fallback"));
        assertEquals("fallback", Json.string(read, "missing", "fallback"));
        assertTrue(Json.list(read, "missing").isEmpty());
    }

    @Test
    void brokenJsonIsRefused() {
        for (String broken : List.of("", "{", "{\"a\":}", "[1,]", "{\"a\" 1}", "nope", "{\"a\":1} trailing")) {
            assertThrows(RuntimeException.class, () -> Json.parse(broken), broken);
        }
        assertThrows(RuntimeException.class, () -> Json.parseObject("[1]"));
    }
}
