package dev.vineel.offers.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferStateMachineTest {

    @Test
    void followsTheHappyPathToLive() {
        OfferStatus s = OfferStatus.DRAFT;
        s = OfferStateMachine.transition(s, OfferAction.SUBMIT);
        assertEquals(OfferStatus.PENDING_APPROVAL, s);
        s = OfferStateMachine.transition(s, OfferAction.APPROVE);
        assertEquals(OfferStatus.APPROVED, s);
        s = OfferStateMachine.transition(s, OfferAction.PUBLISH);
        assertEquals(OfferStatus.PUBLISHING, s);
        assertEquals(OfferStatus.LIVE, OfferStateMachine.transition(s, OfferAction.CONFIRM_SYNC));
        assertEquals(OfferStatus.SYNC_FAILED, OfferStateMachine.transition(s, OfferAction.FAIL_SYNC));
    }

    @Test
    void editReturnsToDraftFromEveryStateExceptPublishing() {
        for (OfferStatus status : OfferStatus.values()) {
            if (status == OfferStatus.PUBLISHING) {
                assertFalse(OfferStateMachine.allows(status, OfferAction.EDIT));
            } else {
                assertEquals(OfferStatus.DRAFT, OfferStateMachine.transition(status, OfferAction.EDIT), status.name());
            }
        }
    }

    @Test
    void rejectsSkippingApproval() {
        InvalidTransitionException e = assertThrows(InvalidTransitionException.class,
                () -> OfferStateMachine.transition(OfferStatus.DRAFT, OfferAction.PUBLISH));
        assertEquals(OfferStatus.DRAFT, e.from());
        assertEquals(OfferAction.PUBLISH, e.action());
        assertTrue(e.getMessage().contains("DRAFT"));
    }

    @Test
    void rejectsApprovingTwiceAndPublishingTwice() {
        assertFalse(OfferStateMachine.allows(OfferStatus.APPROVED, OfferAction.APPROVE));
        assertFalse(OfferStateMachine.allows(OfferStatus.PUBLISHING, OfferAction.PUBLISH));
        assertFalse(OfferStateMachine.allows(OfferStatus.LIVE, OfferAction.PUBLISH));
    }

    @Test
    void onlyTheRelayCanSettleAPublish() {
        assertFalse(OfferStateMachine.allows(OfferStatus.APPROVED, OfferAction.CONFIRM_SYNC));
        assertFalse(OfferStateMachine.allows(OfferStatus.LIVE, OfferAction.FAIL_SYNC));
    }

    @Test
    void listsUserActionsPerState() {
        assertEquals(List.of(OfferAction.EDIT, OfferAction.SUBMIT), OfferStateMachine.userActions(OfferStatus.DRAFT));
        assertEquals(List.of(OfferAction.EDIT, OfferAction.APPROVE), OfferStateMachine.userActions(OfferStatus.PENDING_APPROVAL));
        assertEquals(List.of(OfferAction.EDIT, OfferAction.PUBLISH), OfferStateMachine.userActions(OfferStatus.APPROVED));
        assertEquals(List.of(), OfferStateMachine.userActions(OfferStatus.PUBLISHING));
        assertEquals(List.of(OfferAction.EDIT), OfferStateMachine.userActions(OfferStatus.SYNC_FAILED));
    }
}
