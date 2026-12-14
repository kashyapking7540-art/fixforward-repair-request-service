package com.fixforward.repairrequest.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import com.fixforward.repairrequest.entity.RepairRequest;

class RepairAssessmentSummaryResponseTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void exposesCustomerSummaryWithoutMatchingOnlyFields() throws Exception {
        UUID assessmentId = UUID.randomUUID();
        Instant generatedAt = Instant.parse("2026-12-14T08:00:00Z");
        RepairRequest request = new RepairRequest(UUID.randomUUID(), UUID.randomUUID());
        request.recordAssessment(
                assessmentId,
                "2",
                objectMapper.readTree("""
                        {
                          "faultSummary": "The washer is not draining.",
                          "possibleCauses": [{"cause": "Blocked filter", "reasoning": "Debris may restrict flow.", "confidence": 0.8}],
                          "urgency": "MODERATE",
                          "troubleshootingGuidance": ["Check the drain filter."],
                          "missingInformation": [],
                          "followUpQuestions": [],
                          "recommendedNextSteps": ["Arrange an inspection."],
                          "safetyWarnings": ["Disconnect power first."],
                          "confidence": 0.8,
                          "uncertaintyNotes": "An on-site inspection is required.",
                          "faultCategory": "PLUMBING",
                          "requiredSkills": ["appliance diagnostics"]
                        }
                        """),
                generatedAt,
                "PLUMBING",
                List.of("appliance diagnostics"));

        RepairAssessmentSummaryResponse response = RepairAssessmentSummaryResponse.from(request);

        assertThat(response.assessmentId()).isEqualTo(assessmentId);
        assertThat(response.schemaVersion()).isEqualTo("2");
        assertThat(response.generatedAt()).isEqualTo(generatedAt);
        assertThat(response.summary().path("faultSummary").asString())
                .isEqualTo("The washer is not draining.");
        assertThat(response.summary().has("safetyWarnings")).isTrue();
        assertThat(response.summary().has("faultCategory")).isFalse();
        assertThat(response.summary().has("requiredSkills")).isFalse();
    }

    @Test
    void omitsAssessmentUntilTheCompletionEventHasBeenPersisted() {
        RepairRequest request = new RepairRequest(UUID.randomUUID(), UUID.randomUUID());

        assertThat(RepairAssessmentSummaryResponse.from(request)).isNull();
    }
}
