package dev.vineel.offers.domain;

/** Thrown when an action is not allowed in the offer's current state. */
public class InvalidTransitionException extends RuntimeException {

    private final OfferStatus from;
    private final OfferAction action;

    public InvalidTransitionException(OfferStatus from, OfferAction action) {
        super("Cannot " + action.name().toLowerCase().replace('_', ' ') + " an offer in status " + from);
        this.from = from;
        this.action = action;
    }

    public OfferStatus from() {
        return from;
    }

    public OfferAction action() {
        return action;
    }
}
