package dev.vineel.decisioning.rules;

import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import dev.vineel.decisioning.model.Vocabulary;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Compiles declarative JSON eligibility rules into predicates.
 *
 * <pre>
 * rule   := { "all": [rule, ...] } | { "any": [rule, ...] } | { "not": rule } | leaf
 * leaf   := { "attribute": name, "op": op, "value": v } | { "attribute": name, "op": op, "values": [v, ...] }
 * </pre>
 *
 * Operators depend on the attribute: integers take eq, neq, gt, gte, lt, lte,
 * between (two values) and in; categories take eq, neq, in and notIn; ordered
 * bands also take atLeast and atMost; productsHeld takes holdsAny, holdsAll
 * and holdsNone. Values are checked against the attribute's vocabulary, so a
 * misspelt band fails at compile time instead of silently matching nobody.
 */
public final class RuleCompiler {

    private final ProductDictionary products;

    public RuleCompiler(ProductDictionary products) {
        this.products = products;
    }

    /**
     * Compiles a rule tree. A top-level "all" is kept as a list of clauses so a
     * run can report which clause removed each customer.
     */
    public EligibilityRule compile(JsonValue node) {
        if (!node.isPresent() || node.isNull()) {
            return new EligibilityRule(List.of());
        }
        if (node.isObject() && node.fields().size() == 1 && node.field("all").isPresent()) {
            List<Rule> clauses = new ArrayList<>();
            for (JsonValue item : node.field("all").items()) {
                clauses.add(compileNode(item));
            }
            return new EligibilityRule(clauses);
        }
        return new EligibilityRule(List.of(compileNode(node)));
    }

    Rule compileNode(JsonValue node) {
        Map<String, JsonValue> fields = node.fields();
        if (fields.containsKey("all") || fields.containsKey("any")) {
            if (fields.size() != 1) {
                throw node.error("\"all\" and \"any\" must be the only key of their object");
            }
            boolean all = fields.containsKey("all");
            List<JsonValue> items = node.field(all ? "all" : "any").items();
            if (items.isEmpty()) {
                throw node.error("\"" + (all ? "all" : "any") + "\" needs at least one rule");
            }
            List<Rule> rules = new ArrayList<>();
            for (JsonValue item : items) {
                rules.add(compileNode(item));
            }
            return all ? allOf(rules) : anyOf(rules);
        }
        if (fields.containsKey("not")) {
            if (fields.size() != 1) {
                throw node.error("\"not\" must be the only key of its object");
            }
            Rule inner = compileNode(node.field("not"));
            return new Rule() {
                @Override
                public boolean test(Customer c) {
                    return !inner.test(c);
                }

                @Override
                public String describe() {
                    return "not (" + inner.describe() + ")";
                }
            };
        }
        return compileLeaf(node);
    }

    private Rule compileLeaf(JsonValue node) {
        for (String key : node.fields().keySet()) {
            if (!key.equals("attribute") && !key.equals("op") && !key.equals("value") && !key.equals("values")) {
                throw node.error("unknown key \"" + key + "\"");
            }
        }
        String attributeName = node.field("attribute").asString();
        Attribute attribute = Attribute.byJsonName(attributeName);
        if (attribute == null) {
            throw node.field("attribute").error("unknown attribute \"" + attributeName + "\"");
        }
        String op = node.field("op").asString();
        return switch (attribute.kind()) {
            case INTEGER -> integerRule(node, attribute, op);
            case CATEGORY -> categoryRule(node, attribute, op);
            case ORDERED -> orderedRule(node, attribute, op);
            case PRODUCT_SET -> productRule(node, op);
        };
    }

    private Rule integerRule(JsonValue node, Attribute attribute, String op) {
        ToIntFunction<Customer> get = attribute == Attribute.AGE ? c -> c.age : c -> c.tenureMonths;
        String name = attribute.jsonName();
        switch (op) {
            case "eq", "neq", "gt", "gte", "lt", "lte" -> {
                int v = node.field("value").asInt();
                String symbol = switch (op) {
                    case "eq" -> "=";
                    case "neq" -> "!=";
                    case "gt" -> ">";
                    case "gte" -> ">=";
                    case "lt" -> "<";
                    default -> "<=";
                };
                String text = name + " " + symbol + " " + v;
                return switch (op) {
                    case "eq" -> leaf(text, c -> get.applyAsInt(c) == v);
                    case "neq" -> leaf(text, c -> get.applyAsInt(c) != v);
                    case "gt" -> leaf(text, c -> get.applyAsInt(c) > v);
                    case "gte" -> leaf(text, c -> get.applyAsInt(c) >= v);
                    case "lt" -> leaf(text, c -> get.applyAsInt(c) < v);
                    default -> leaf(text, c -> get.applyAsInt(c) <= v);
                };
            }
            case "between" -> {
                List<JsonValue> values = node.field("values").items();
                if (values.size() != 2) {
                    throw node.field("values").error("\"between\" takes exactly two values");
                }
                int lo = values.get(0).asInt();
                int hi = values.get(1).asInt();
                if (lo > hi) {
                    throw node.field("values").error("lower bound " + lo + " is above upper bound " + hi);
                }
                return leaf(name + " between " + lo + " and " + hi, c -> {
                    int x = get.applyAsInt(c);
                    return x >= lo && x <= hi;
                });
            }
            case "in" -> {
                List<JsonValue> values = nonEmpty(node.field("values"));
                int[] allowed = new int[values.size()];
                for (int i = 0; i < allowed.length; i++) {
                    allowed[i] = values.get(i).asInt();
                }
                return leaf(name + " in " + java.util.Arrays.toString(allowed), c -> {
                    int x = get.applyAsInt(c);
                    for (int a : allowed) {
                        if (a == x) {
                            return true;
                        }
                    }
                    return false;
                });
            }
            default -> throw node.field("op").error("operator \"" + op + "\" does not apply to " + name);
        }
    }

    private Rule categoryRule(JsonValue node, Attribute attribute, String op) {
        java.util.function.Function<Customer, String> get = switch (attribute) {
            case PROVINCE -> c -> c.province;
            case LANGUAGE -> c -> c.language;
            case SEGMENT -> c -> c.segment;
            default -> c -> c.kycStatus;
        };
        String name = attribute.jsonName();
        switch (op) {
            case "eq", "neq" -> {
                String v = categoryValue(node.field("value"), attribute);
                boolean eq = op.equals("eq");
                return leaf(name + (eq ? " = " : " != ") + v, c -> v.equals(get.apply(c)) == eq);
            }
            case "in", "notIn" -> {
                List<String> values = categoryValues(node.field("values"), attribute);
                java.util.Set<String> set = java.util.Set.copyOf(values);
                boolean in = op.equals("in");
                return leaf(name + (in ? " in " : " not in ") + values, c -> set.contains(get.apply(c)) == in);
            }
            default -> throw node.field("op").error("operator \"" + op + "\" does not apply to " + name);
        }
    }

    private Rule orderedRule(JsonValue node, Attribute attribute, String op) {
        ToIntFunction<Customer> rank = attribute == Attribute.CREDIT_SCORE_BAND
                ? c -> c.creditScoreRank : c -> c.incomeRank;
        List<String> bands = attribute.vocabulary();
        String name = attribute.jsonName();
        switch (op) {
            case "atLeast", "atMost", "eq", "neq" -> {
                String v = categoryValue(node.field("value"), attribute);
                int r = bands.indexOf(v);
                return switch (op) {
                    case "atLeast" -> leaf(name + " at least " + v, c -> rank.applyAsInt(c) >= r);
                    case "atMost" -> leaf(name + " at most " + v, c -> rank.applyAsInt(c) <= r);
                    case "eq" -> leaf(name + " = " + v, c -> rank.applyAsInt(c) == r);
                    default -> leaf(name + " != " + v, c -> rank.applyAsInt(c) != r);
                };
            }
            case "in", "notIn" -> {
                List<String> values = categoryValues(node.field("values"), attribute);
                boolean[] allowed = new boolean[bands.size()];
                for (String v : values) {
                    allowed[bands.indexOf(v)] = true;
                }
                boolean in = op.equals("in");
                return leaf(name + (in ? " in " : " not in ") + values, c -> allowed[rank.applyAsInt(c)] == in);
            }
            default -> throw node.field("op").error("operator \"" + op + "\" does not apply to " + name);
        }
    }

    private Rule productRule(JsonValue node, String op) {
        List<JsonValue> values = nonEmpty(node.field("values"));
        List<String> codes = new ArrayList<>();
        for (JsonValue v : values) {
            String code = v.asString();
            if (!Vocabulary.isCode(code)) {
                throw v.error("\"" + code + "\" is not a product code");
            }
            codes.add(code);
        }
        long mask = products.maskFor(codes);
        return switch (op) {
            case "holdsAny" -> leaf("productsHeld holds any of " + codes, c -> (c.holdings & mask) != 0);
            case "holdsAll" -> leaf("productsHeld holds all of " + codes, c -> (c.holdings & mask) == mask);
            case "holdsNone" -> leaf("productsHeld holds none of " + codes, c -> (c.holdings & mask) == 0);
            default -> throw node.field("op").error("operator \"" + op + "\" does not apply to productsHeld");
        };
    }

    private static String categoryValue(JsonValue value, Attribute attribute) {
        String v = value.asString();
        List<String> vocabulary = attribute.vocabulary();
        if (vocabulary != null && !vocabulary.contains(v)) {
            throw value.error("\"" + v + "\" is not a valid " + attribute.jsonName() + "; expected one of " + vocabulary);
        }
        if (vocabulary == null && !Vocabulary.isCode(v)) {
            throw value.error("\"" + v + "\" is not a valid " + attribute.jsonName() + " code");
        }
        return v;
    }

    private static List<String> categoryValues(JsonValue values, Attribute attribute) {
        List<String> out = new ArrayList<>();
        for (JsonValue v : nonEmpty(values)) {
            out.add(categoryValue(v, attribute));
        }
        return out;
    }

    private static List<JsonValue> nonEmpty(JsonValue values) {
        List<JsonValue> items = values.items();
        if (items.isEmpty()) {
            throw values.error("needs at least one value");
        }
        return items;
    }

    private static Rule allOf(List<Rule> rules) {
        Rule[] array = rules.toArray(new Rule[0]);
        return new Rule() {
            @Override
            public boolean test(Customer c) {
                for (Rule r : array) {
                    if (!r.test(c)) {
                        return false;
                    }
                }
                return true;
            }

            @Override
            public String describe() {
                return "all of (" + join(array) + ")";
            }
        };
    }

    private static Rule anyOf(List<Rule> rules) {
        Rule[] array = rules.toArray(new Rule[0]);
        return new Rule() {
            @Override
            public boolean test(Customer c) {
                for (Rule r : array) {
                    if (r.test(c)) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public String describe() {
                return "any of (" + join(array) + ")";
            }
        };
    }

    private static String join(Rule[] rules) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rules.length; i++) {
            if (i > 0) {
                sb.append("; ");
            }
            sb.append(rules[i].describe());
        }
        return sb.toString();
    }

    private static Rule leaf(String text, java.util.function.Predicate<Customer> predicate) {
        return new Rule() {
            @Override
            public boolean test(Customer c) {
                return predicate.test(c);
            }

            @Override
            public String describe() {
                return text;
            }
        };
    }
}
