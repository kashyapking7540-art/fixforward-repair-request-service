package com.fixforward.repairrequest.dto.response;

import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fixforward.repairrequest.entity.RepairRequest;
import com.fixforward.repairrequest.entity.RepairRequestStatus;

public record RepairRequestResponse(
        UUID id,
        UUID customerId,
        UUID productId,
        RepairRequestStatus status,
        Instant requestedAppointmentStart,
        Instant requestedAppointmentEnd,
        List<UUID> attachmentDocumentIds,
        FaultDetailsResponse faultDetails,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        RepairAssessmentSummaryResponse aiAssessment
) {

    public static RepairRequestResponse from(RepairRequest request) {

        return new RepairRequestResponse(
                request.getId(),
                request.getCustomerId(),
                request.getProductId(),
                request.getStatus(),
                request.getRequestedAppointmentStart(),
                request.getRequestedAppointmentEnd(),
                List.copyOf(request.getAttachmentDocumentIds()),
                FaultDetailsResponse.from(request.getFaultDetails()),
                request.getCreatedAt(),
                request.getUpdatedAt(),
                RepairAssessmentSummaryResponse.from(request)
        );
    }
}
