package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.Approval;

import java.time.OffsetDateTime;

public record ApprovalResponse(int version, String contentHash, String approvedBy, OffsetDateTime approvedAt) {

    public static ApprovalResponse from(Approval approval) {
        return approval == null ? null
                : new ApprovalResponse(approval.version(), approval.contentHash(), approval.approvedBy(), approval.approvedAt());
    }
}
