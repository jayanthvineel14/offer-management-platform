package dev.vineel.offers.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestIdsTest {

    @Test
    void keepsSafeIds() {
        assertEquals("abc-123_x.y:z", RequestIds.resolve("abc-123_x.y:z"));
    }

    @Test
    void replacesMissingOrUnsafeIds() {
        String uuidPattern = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
        assertTrue(RequestIds.resolve(null).matches(uuidPattern));
        assertTrue(RequestIds.resolve("").matches(uuidPattern));
        assertNotEquals("line\nbreak", RequestIds.resolve("line\nbreak"));
        assertNotEquals("x".repeat(129), RequestIds.resolve("x".repeat(129)));
    }
}
