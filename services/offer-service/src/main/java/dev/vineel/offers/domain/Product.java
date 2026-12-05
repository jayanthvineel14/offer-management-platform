package dev.vineel.offers.domain;

import java.util.List;
import java.util.Optional;

/**
 * A product offers can be made for: its terms schema, the age a customer must
 * have reached, and how holdings affect who may receive it.
 *
 * @param tier           card tier or variant, null when the product has none
 * @param ageOfMajority  the customer must also have reached the age of majority in their province
 * @param excludeIfHolds products whose holders must not receive this offer
 * @param requiresAnyOf  products of which the customer must hold at least one (a renewal needs a mortgage)
 */
public record Product(
        String code,
        String name,
        ProductType type,
        String tier,
        List<TermField> terms,
        List<TermConstraint> constraints,
        int minimumAge,
        boolean ageOfMajority,
        List<String> excludeIfHolds,
        List<String> requiresAnyOf) {

    public Product {
        terms = List.copyOf(terms);
        constraints = List.copyOf(constraints);
        excludeIfHolds = List.copyOf(excludeIfHolds);
        requiresAnyOf = List.copyOf(requiresAnyOf);
    }

    public Optional<TermField> term(String name) {
        return terms.stream().filter(t -> t.name().equals(name)).findFirst();
    }

    public List<String> disclaimerPhrases() {
        return type.disclaimerPhrases();
    }
}
