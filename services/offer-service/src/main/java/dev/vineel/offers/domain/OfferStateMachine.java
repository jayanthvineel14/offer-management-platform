package dev.vineel.offers.domain;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Allowed offer transitions.
 *
 * <pre>
 * DRAFT -submit-> PENDING_APPROVAL -approve-> APPROVED -publish-> PUBLISHING -confirm-> LIVE
 *                                                                 PUBLISHING -fail----> SYNC_FAILED
 * edit: DRAFT, PENDING_APPROVAL, APPROVED, LIVE, SYNC_FAILED -> DRAFT (new version)
 * </pre>
 *
 * An edit is refused while PUBLISHING: the event for the current version is
 * in flight and its outcome has to be recorded against that version.
 */
public final class OfferStateMachine {

    private static final Map<OfferStatus, Map<OfferAction, OfferStatus>> TRANSITIONS = new EnumMap<>(OfferStatus.class);

    static {
        allow(OfferStatus.DRAFT, OfferAction.EDIT, OfferStatus.DRAFT);
        allow(OfferStatus.DRAFT, OfferAction.SUBMIT, OfferStatus.PENDING_APPROVAL);

        allow(OfferStatus.PENDING_APPROVAL, OfferAction.EDIT, OfferStatus.DRAFT);
        allow(OfferStatus.PENDING_APPROVAL, OfferAction.APPROVE, OfferStatus.APPROVED);

        allow(OfferStatus.APPROVED, OfferAction.EDIT, OfferStatus.DRAFT);
        allow(OfferStatus.APPROVED, OfferAction.PUBLISH, OfferStatus.PUBLISHING);

        allow(OfferStatus.PUBLISHING, OfferAction.CONFIRM_SYNC, OfferStatus.LIVE);
        allow(OfferStatus.PUBLISHING, OfferAction.FAIL_SYNC, OfferStatus.SYNC_FAILED);

        allow(OfferStatus.LIVE, OfferAction.EDIT, OfferStatus.DRAFT);
        allow(OfferStatus.SYNC_FAILED, OfferAction.EDIT, OfferStatus.DRAFT);
    }

    private OfferStateMachine() {
    }

    private static void allow(OfferStatus from, OfferAction action, OfferStatus to) {
        TRANSITIONS.computeIfAbsent(from, s -> new EnumMap<>(OfferAction.class)).put(action, to);
    }

    public static Optional<OfferStatus> next(OfferStatus from, OfferAction action) {
        return Optional.ofNullable(TRANSITIONS.getOrDefault(from, Map.of()).get(action));
    }

    public static boolean allows(OfferStatus from, OfferAction action) {
        return next(from, action).isPresent();
    }

    /** Returns the target state or throws if the action is not allowed. */
    public static OfferStatus transition(OfferStatus from, OfferAction action) {
        return next(from, action).orElseThrow(() -> new InvalidTransitionException(from, action));
    }

    /** Actions a person may take from the given state, in declaration order. */
    public static List<OfferAction> userActions(OfferStatus from) {
        return TRANSITIONS.getOrDefault(from, Map.of()).keySet().stream()
                .filter(OfferAction::userAction)
                .sorted()
                .toList();
    }
}
