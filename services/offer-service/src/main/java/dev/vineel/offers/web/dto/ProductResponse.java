package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.Product;
import dev.vineel.offers.domain.ProductType;
import dev.vineel.offers.domain.TermConstraint;
import dev.vineel.offers.domain.TermField;
import dev.vineel.offers.domain.TermType;

import java.math.BigDecimal;
import java.util.List;

/** A product with its terms schema, so the web app can build the terms form for it. */
public record ProductResponse(
        String code,
        String name,
        ProductType type,
        String typeLabel,
        String tier,
        int minimumAge,
        boolean ageOfMajority,
        List<String> excludeIfHolds,
        List<String> requiresAnyOf,
        List<String> disclaimerPhrases,
        List<Term> terms,
        List<Constraint> constraints) {

    public record Term(String name, String label, TermType type, boolean required, BigDecimal min, BigDecimal max,
                       int scale, String unit, List<String> options) {

        static Term from(TermField f) {
            return new Term(f.name(), f.label(), f.type(), f.required(), f.min(), f.max(), f.scale(), f.unit(), f.options());
        }
    }

    public record Constraint(TermConstraint.Kind kind, String field, String other) {

        static Constraint from(TermConstraint c) {
            return new Constraint(c.kind(), c.field(), c.other());
        }
    }

    public static ProductResponse from(Product p) {
        return new ProductResponse(p.code(), p.name(), p.type(), p.type().label(), p.tier(), p.minimumAge(),
                p.ageOfMajority(), p.excludeIfHolds(), p.requiresAnyOf(), p.disclaimerPhrases(),
                p.terms().stream().map(Term::from).toList(),
                p.constraints().stream().map(Constraint::from).toList());
    }
}
