package dev.vineel.offers.domain;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OfferTest {

    private static final OffsetDateTime T0 = OffsetDateTime.of(2026, 3, 1, 9, 0, 0, 0, ZoneOffset.UTC);

    @Test
    void newOfferStartsAsDraftVersionOne() {
        Offer offer = Offer.create(UUID.randomUUID(), "alice", T0);
        assertEquals(OfferStatus.DRAFT, offer.status());
        assertEquals(1, offer.currentVersion());
        assertNull(offer.liveVersion());
    }

    @Test
    void confirmingSyncRecordsTheLiveVersion() {
        Offer publishing = new Offer(UUID.randomUUID(), OfferStatus.PUBLISHING, 3, 1, "alice", T0, T0);
        Offer live = publishing.apply(OfferAction.CONFIRM_SYNC, T0.plusMinutes(1));
        assertEquals(OfferStatus.LIVE, live.status());
        assertEquals(Integer.valueOf(3), live.liveVersion());
        assertEquals(T0.plusMinutes(1), live.updatedAt());
    }

    @Test
    void editingALiveOfferKeepsTheLiveVersion() {
        Offer live = new Offer(UUID.randomUUID(), OfferStatus.LIVE, 2, 2, "alice", T0, T0);
        Offer edited = live.nextVersion(T0.plusDays(1));
        assertEquals(OfferStatus.DRAFT, edited.status());
        assertEquals(3, edited.currentVersion());
        assertEquals(Integer.valueOf(2), edited.liveVersion());
    }

    @Test
    void editsMustGoThroughNextVersion() {
        Offer offer = Offer.create(UUID.randomUUID(), "alice", T0);
        assertThrows(IllegalArgumentException.class, () -> offer.apply(OfferAction.EDIT, T0));
    }

    @Test
    void failingSyncKeepsThePreviousLiveVersion() {
        Offer publishing = new Offer(UUID.randomUUID(), OfferStatus.PUBLISHING, 2, 1, "alice", T0, T0);
        Offer failed = publishing.apply(OfferAction.FAIL_SYNC, T0);
        assertEquals(OfferStatus.SYNC_FAILED, failed.status());
        assertEquals(Integer.valueOf(1), failed.liveVersion());
    }
}
