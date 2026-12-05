package dev.vineel.decisioning.rules;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonException;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleCompilerTest {

    private ProductDictionary products;
    private RuleCompiler compiler;
    private Customer c;

    @BeforeEach
    void setUp() {
        products = new ProductDictionary();
        compiler = new RuleCompiler(products);
        c = TestSupport.customer(TestSupport.key(1));
    }

    private Rule rule(String json) {
        return compiler.compileNode(JsonValue.root(Json.parse(json)));
    }

    private String error(String json) {
        return assertThrows(JsonException.class, () -> rule(json)).getMessage();
    }

    @Test
    void integerOperators() {
        c.age = 30;
        assertTrue(rule("{\"attribute\": \"age\", \"op\": \"gte\", \"value\": 30}").test(c));
        assertFalse(rule("{\"attribute\": \"age\", \"op\": \"gt\", \"value\": 30}").test(c));
        assertTrue(rule("{\"attribute\": \"age\", \"op\": \"lte\", \"value\": 30}").test(c));
        assertFalse(rule("{\"attribute\": \"age\", \"op\": \"lt\", \"value\": 30}").test(c));
        assertTrue(rule("{\"attribute\": \"age\", \"op\": \"eq\", \"value\": 30}").test(c));
        assertFalse(rule("{\"attribute\": \"age\", \"op\": \"neq\", \"value\": 30}").test(c));
        assertTrue(rule("{\"attribute\": \"age\", \"op\": \"between\", \"values\": [25, 30]}").test(c));
        assertFalse(rule("{\"attribute\": \"age\", \"op\": \"between\", \"values\": [31, 40]}").test(c));
        assertTrue(rule("{\"attribute\": \"tenureMonths\", \"op\": \"in\", \"values\": [12, 60]}").test(c));
        assertEquals("age between 25 and 30", rule("{\"attribute\": \"age\", \"op\": \"between\", \"values\": [25, 30]}").describe());
    }

    @Test
    void categoriesAreCheckedAgainstTheirVocabulary() {
        assertTrue(rule("{\"attribute\": \"province\", \"op\": \"in\", \"values\": [\"ON\", \"QC\"]}").test(c));
        assertFalse(rule("{\"attribute\": \"province\", \"op\": \"notIn\", \"values\": [\"ON\"]}").test(c));
        assertTrue(rule("{\"attribute\": \"language\", \"op\": \"eq\", \"value\": \"EN\"}").test(c));
        assertTrue(rule("{\"attribute\": \"segment\", \"op\": \"neq\", \"value\": \"STUDENT\"}").test(c));
        assertTrue(rule("{\"attribute\": \"kycStatus\", \"op\": \"eq\", \"value\": \"COMPLETE\"}").test(c));
        assertEquals("values[1]: \"XX\" is not a valid province; expected one of "
                        + "[AB, BC, MB, NB, NL, NS, NT, NU, ON, PE, QC, SK, YT]",
                error("{\"attribute\": \"province\", \"op\": \"in\", \"values\": [\"ON\", \"XX\"]}"));
        assertTrue(error("{\"attribute\": \"segment\", \"op\": \"eq\", \"value\": \"mass retail\"}")
                .contains("is not a valid segment code"));
    }

    @Test
    void orderedBandsCompareByRank() {
        c.creditScoreBand = "GOOD";
        c.creditScoreRank = 2;
        assertTrue(rule("{\"attribute\": \"creditScoreBand\", \"op\": \"atLeast\", \"value\": \"GOOD\"}").test(c));
        assertFalse(rule("{\"attribute\": \"creditScoreBand\", \"op\": \"atLeast\", \"value\": \"VERY_GOOD\"}").test(c));
        assertTrue(rule("{\"attribute\": \"creditScoreBand\", \"op\": \"atMost\", \"value\": \"GOOD\"}").test(c));
        assertTrue(rule("{\"attribute\": \"incomeBand\", \"op\": \"in\", \"values\": [\"60K_100K\"]}").test(c));
        assertFalse(rule("{\"attribute\": \"incomeBand\", \"op\": \"notIn\", \"values\": [\"60K_100K\"]}").test(c));
        assertTrue(error("{\"attribute\": \"creditScoreBand\", \"op\": \"atLeast\", \"value\": \"GOOOD\"}")
                .startsWith("value: \"GOOOD\" is not a valid creditScoreBand"));
    }

    @Test
    void productRulesUseTheRunDictionary() {
        Rule any = rule("{\"attribute\": \"productsHeld\", \"op\": \"holdsAny\", \"values\": [\"MTG\", \"PL-LOAN\"]}");
        Rule all = rule("{\"attribute\": \"productsHeld\", \"op\": \"holdsAll\", \"values\": [\"MTG\", \"PL-LOAN\"]}");
        Rule none = rule("{\"attribute\": \"productsHeld\", \"op\": \"holdsNone\", \"values\": [\"MTG\"]}");
        products.freeze();
        c.holdings = products.maskFor(List.of("MTG"));
        assertTrue(any.test(c));
        assertFalse(all.test(c));
        assertFalse(none.test(c));
        c.holdings = products.maskFor(List.of("MTG", "PL-LOAN"));
        assertTrue(all.test(c));
        assertEquals("productsHeld holds any of [MTG, PL-LOAN]", any.describe());
    }

    @Test
    void combinatorsNest() {
        Rule r = rule("""
                {"any": [
                  {"attribute": "age", "op": "gte", "value": 65},
                  {"not": {"attribute": "province", "op": "in", "values": ["ON"]}}
                ]}""");
        assertFalse(r.test(c));
        c.age = 70;
        assertTrue(r.test(c));
        assertEquals("any of (age >= 65; not (province in [ON]))", r.describe());
    }

    @Test
    void topLevelAllIsSplitIntoClauses() {
        EligibilityRule rule = compiler.compile(JsonValue.root(Json.parse("""
                {"all": [
                  {"attribute": "age", "op": "gte", "value": 18},
                  {"attribute": "creditScoreBand", "op": "atLeast", "value": "EXCELLENT"}
                ]}""")));
        assertEquals(2, rule.clauseCount());
        assertEquals(1, rule.firstFailingClause(c));
        assertEquals("creditScoreBand at least EXCELLENT", rule.describe(1));
        EligibilityRule none = compiler.compile(JsonValue.root(Json.parse("{}")).field("eligibility"));
        assertEquals(0, none.clauseCount());
        assertTrue(none.test(c));
    }

    @Test
    void invalidRulesAreRejectedWithTheirPath() {
        assertEquals("attribute: unknown attribute \"agee\"", error("{\"attribute\": \"agee\", \"op\": \"gte\", \"value\": 1}"));
        assertEquals("op: operator \"atLeast\" does not apply to age",
                error("{\"attribute\": \"age\", \"op\": \"atLeast\", \"value\": 1}"));
        assertEquals("values: lower bound 9 is above upper bound 1",
                error("{\"attribute\": \"age\", \"op\": \"between\", \"values\": [9, 1]}"));
        assertEquals("values: needs at least one value",
                error("{\"attribute\": \"province\", \"op\": \"in\", \"values\": []}"));
        assertEquals("$: unknown key \"vale\"", error("{\"attribute\": \"age\", \"op\": \"gte\", \"vale\": 1}"));
        assertEquals("all[0].value: expected a number",
                error("{\"all\": [{\"attribute\": \"age\", \"op\": \"gte\", \"value\": \"18\"}]}"));
        assertEquals("$: \"all\" needs at least one rule", error("{\"all\": []}"));
    }
}
