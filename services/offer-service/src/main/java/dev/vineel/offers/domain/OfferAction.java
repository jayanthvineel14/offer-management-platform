package dev.vineel.offers.domain;

/**
 * Things that move an offer between states. The last two are triggered by the
 * outbox relay rather than by a person.
 */
public enum OfferAction {
    EDIT(true),
    SUBMIT(true),
    APPROVE(true),
    PUBLISH(true),
    CONFIRM_SYNC(false),
    FAIL_SYNC(false);

    private final boolean userAction;

    OfferAction(boolean userAction) {
        this.userAction = userAction;
    }

    public boolean userAction() {
        return userAction;
    }
}
