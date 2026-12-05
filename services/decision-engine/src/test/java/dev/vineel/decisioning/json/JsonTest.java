package dev.vineel.decisioning.json;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonTest {

    @Test
    void parsesNestedValuesAndKeepsDecimalsExact() {
        Object parsed = Json.parse("{\"a\": [1, 0.10, -2.5e3, true, false, null], \"b\": {\"c\": \"x\"}}");
        Map<?, ?> root = (Map<?, ?>) parsed;
        List<?> a = (List<?>) root.get("a");
        assertEquals(new BigDecimal("1"), a.get(0));
        assertEquals(new BigDecimal("0.10"), a.get(1));
        assertEquals(new BigDecimal("-2.5e3"), a.get(2));
        assertEquals(Boolean.TRUE, a.get(3));
        assertEquals(Boolean.FALSE, a.get(4));
        assertNull(a.get(5));
        assertEquals("x", ((Map<?, ?>) root.get("b")).get("c"));
    }

    @Test
    void decodesEscapes() {
        assertEquals("a\"b\\c/d\n\u00e9\t", Json.parse("\"a\\\"b\\\\c\\/d\\n\\u00e9\\t\""));
    }

    @Test
    void rejectsMalformedDocumentsWithAPosition() {
        for (String bad : List.of("{\"a\": 1,}", "[1 2]", "{\"a\": 1, \"a\": 2}", "[01]", "\"open", "{a: 1}",
                "[1] x", "-", "1.", "\"\\q\"", "")) {
            JsonException e = assertThrows(JsonException.class, () -> Json.parse(bad), bad);
            assertTrue(e.getMessage().startsWith("Invalid JSON at line 1, column"), e.getMessage());
        }
        assertTrue(assertThrows(JsonException.class, () -> Json.parse("{\"a\": 1, \"a\": 2}"))
                .getMessage().contains("duplicate key \"a\""));
    }

    @Test
    void limitsNesting() {
        String deep = "[".repeat(65) + "]".repeat(65);
        assertTrue(assertThrows(JsonException.class, () -> Json.parse(deep)).getMessage().contains("nesting"));
        Json.parse("[".repeat(64) + "]".repeat(64));
    }

    @Test
    void valueAccessorsNameThePathOfAShapeError() {
        JsonValue root = JsonValue.root(Json.parse("{\"offers\": [{\"version\": \"one\"}]}"));
        JsonValue version = root.field("offers").items().get(0).field("version");
        assertEquals("offers[0].version: expected a number",
                assertThrows(JsonException.class, version::asInt).getMessage());
        assertEquals("offers[0].missing: is required",
                assertThrows(JsonException.class, () -> root.field("offers").items().get(0).field("missing").asString())
                        .getMessage());
    }

    @Test
    void writerOutputIsStableAndParsesBack() {
        JsonWriter w = new JsonWriter().beginObject()
                .field("name", "quote \" and newline \n")
                .field("count", 3)
                .field("rate", new BigDecimal("4.500"))
                .field("zero", new BigDecimal("0.00"))
                .field("ok", true);
        w.name("list").beginArray().value(1).value("two").endArray();
        w.name("empty").beginObject().endObject();
        String json = w.endObject().toJson();
        assertEquals("""
                {
                  "name": "quote \\" and newline \\n",
                  "count": 3,
                  "rate": 4.5,
                  "zero": 0,
                  "ok": true,
                  "list": [
                    1,
                    "two"
                  ],
                  "empty": {}
                }
                """, json);
        Map<?, ?> back = (Map<?, ?>) Json.parse(json);
        assertEquals("quote \" and newline \n", back.get("name"));
    }
}
