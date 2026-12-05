package dev.vineel.decisioning.rules;

import dev.vineel.decisioning.model.Customer;

/** A compiled eligibility predicate. Implementations are immutable and thread-safe. */
public interface Rule {

    boolean test(Customer customer);

    /** Human-readable form used in run summaries, for example {@code age >= 21}. */
    String describe();
}
