package dev.vineel.decisioning.rules;

import dev.vineel.decisioning.model.Customer;

import java.util.List;

/**
 * An offer's eligibility as an ordered list of clauses that must all hold.
 * Evaluation stops at the first failing clause, whose index the funnel
 * records so a run summary can say which rule removed how many customers.
 */
public final class EligibilityRule {

    private final Rule[] clauses;

    public EligibilityRule(List<Rule> clauses) {
        this.clauses = clauses.toArray(new Rule[0]);
    }

    /** Index of the first clause the customer fails, or -1 when eligible. */
    public int firstFailingClause(Customer customer) {
        for (int i = 0; i < clauses.length; i++) {
            if (!clauses[i].test(customer)) {
                return i;
            }
        }
        return -1;
    }

    public boolean test(Customer customer) {
        return firstFailingClause(customer) < 0;
    }

    public int clauseCount() {
        return clauses.length;
    }

    public String describe(int clause) {
        return clauses[clause].describe();
    }
}
