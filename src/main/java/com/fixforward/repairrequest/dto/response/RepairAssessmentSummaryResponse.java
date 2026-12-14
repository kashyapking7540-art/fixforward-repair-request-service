package com.fixforward.repairrequest.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import com.fixforward.repairrequest.entity.RepairRequest;

public record RepairAssessmentSummaryResponse(
        UUID assessmentId,
        String schemaVersion,
        Instant generatedAt,
        JsonNode summary
) {
    private static final List<String> CUSTOMER_SUMMARY_FIELDS = List.of(
            "faultSummary",
            "possibleCauses",
            "urgency",
            "troubleshootingGuidance",
            "missingInformation",
            "followUpQuestions",
            "recommendedNextSteps",
            "safetyWarnings",
            "confidence",
            "uncertaintyNotes"
    );

    public static RepairAssessmentSummaryResponse from(RepairRequest request) {
        JsonNode assessment = request.getAssessmentPayload();
        if (assessment == null) return null;

        ObjectNode summary = JsonNodeFactory.instance.objectNode();
        for (String field : CUSTOMER_SUMMARY_FIELDS) {
            JsonNode value = assessment.get(field);
            if (value != null && !value.isNull()) {
                summary.set(field, value.deepCopy());
            }
        }

        return new RepairAssessmentSummaryResponse(
                request.getAssessmentId(),
                request.getAssessmentSchemaVersion(),
                request.getAssessmentGeneratedAt(),
                summary);
    }
}
