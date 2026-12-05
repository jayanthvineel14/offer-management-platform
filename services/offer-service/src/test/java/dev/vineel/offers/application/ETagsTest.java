package dev.vineel.offers.application;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ETagsTest {

    @Test
    void formatsAsAQuotedVersion() {
        assertEquals("\"7\"", ETags.of(7));
    }

    @Test
    void parsesStrongWeakAndBareTags() {
        assertEquals(OptionalInt.of(3), ETags.parseVersion("\"3\""));
        assertEquals(OptionalInt.of(3), ETags.parseVersion(" W/\"3\" "));
        assertEquals(OptionalInt.of(12), ETags.parseVersion("12"));
    }

    @Test
    void rejectsAnythingThatIsNotOneVersion() {
        assertEquals(OptionalInt.empty(), ETags.parseVersion(null));
        assertEquals(OptionalInt.empty(), ETags.parseVersion(""));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("*"));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("\"1\", \"2\""));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("\"0\""));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("\"-1\""));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("\"abc\""));
        assertEquals(OptionalInt.empty(), ETags.parseVersion("99999999999"));
    }
}
