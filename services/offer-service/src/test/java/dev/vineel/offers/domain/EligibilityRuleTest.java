package dev.vineel.offers.domain;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EligibilityRuleTest {

    @Test
    void normalizesValuesIntoASortedSet() {
        EligibilityRule rule = new EligibilityRule(RuleType.PROVINCE, Arrays.asList(" qc", "ON", null, "", "QC"));
        assertEquals(List.of("ON", "QC"), rule.values());
    }

    @Test
    void treatsMissingValuesAsEmpty() {
        assertEquals(List.of(), new EligibilityRule(RuleType.SEGMENT, null).values());
    }

    @Test
    void normalizesAudienceChannels() {
        Audience audience = new Audience(" MASS_RETAIL ", List.of("sms", "EMAIL", "SMS"), 5, 50, java.math.BigDecimal.ONE, 10);
        assertEquals("MASS_RETAIL", audience.segmentCode());
        assertEquals(List.of("EMAIL", "SMS"), audience.channels());
    }
}
