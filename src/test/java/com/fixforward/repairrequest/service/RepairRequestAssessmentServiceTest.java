package com.fixforward.repairrequest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import com.fixforward.repairrequest.entity.RepairRequest;
import com.fixforward.repairrequest.entity.RepairRequestEventInboxEntry;
import com.fixforward.repairrequest.entity.RepairRequestEventOutboxEntry;
import com.fixforward.repairrequest.entity.RepairRequestStatus;
import com.fixforward.repairrequest.event.AIRepairAssessmentCompletedData;
import com.fixforward.repairrequest.event.AIRepairAssessmentCompletedEvent;
import com.fixforward.repairrequest.event.AIRepairAssessmentFailedData;
import com.fixforward.repairrequest.event.AIRepairAssessmentFailedEvent;
import com.fixforward.repairrequest.repository.RepairRequestEventInboxRepository;
import com.fixforward.repairrequest.repository.RepairRequestEventOutboxRepository;
import com.fixforward.repairrequest.repository.RepairRequestRepository;

class RepairRequestAssessmentServiceTest {
    @Mock private RepairRequestRepository repository;
    @Mock private RepairRequestEventInboxRepository inboxRepository;
    @Mock private RepairRequestEventOutboxRepository outboxRepository;

    private RepairRequestAssessmentService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        objectMapper = new ObjectMapper();
        service = new RepairRequestAssessmentService(
                repository, inboxRepository, outboxRepository, objectMapper);
    }

    @Test
    void successfulAssessmentPersistsMatchingHintsReadinessAndOutboxAtomically() throws Exception {
        UUID id = UUID.randomUUID();
        RepairRequest request = request(id);
        when(repository.findById(id)).thenReturn(Optional.of(request));

        service.markAssessmentCompleted(completedEvent(id));

        assertThat(request.getStatus()).isEqualTo(RepairRequestStatus.READY_FOR_MATCHING);
        assertThat(request.getAssessmentId()).isNotNull();
        assertThat(request.getAssessmentSchemaVersion()).isEqualTo("2");
        assertThat(request.getAssessmentPayload().path("faultSummary").asString())
                .isEqualTo("The washer is not draining.");
        assertThat(request.getAssessmentGeneratedAt()).isNotNull();
        assertThat(request.getFaultCategory()).isEqualTo("DRAINAGE");
        assertThat(request.getRequiredSkills())
                .containsExactly("washing-machine-repair", "drainage");
        verify(repository).saveAndFlush(request);
        verify(inboxRepository).saveAndFlush(any(RepairRequestEventInboxEntry.class));
        verify(outboxRepository).saveAndFlush(any(RepairRequestEventOutboxEntry.class));
    }

    @Test
    void duplicateCompletionEventIsIgnoredByEventId() throws Exception {
        UUID id = UUID.randomUUID();
        AIRepairAssessmentCompletedEvent event = completedEvent(id);
        when(inboxRepository.existsById(event.eventId())).thenReturn(true);

        service.markAssessmentCompleted(event);

        verifyNoInteractions(repository);
        verify(outboxRepository, never()).saveAndFlush(any());
    }

    @Test
    void generalStatusTransitionCannotSkipAssessment() {
        RepairRequest pending = request(UUID.randomUUID());
        assertThatThrownBy(() -> pending.transitionTo(RepairRequestStatus.READY_FOR_MATCHING))
                .isInstanceOf(RuntimeException.class);
        RepairRequest retrying = request(UUID.randomUUID());
        retrying.transitionTo(RepairRequestStatus.RETRYING);
        assertThatThrownBy(() -> retrying.transitionTo(RepairRequestStatus.READY_FOR_MATCHING))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void terminalAssessmentFailureFailsRequestAndDoesNotCreateReadinessEvent() {
        UUID id = UUID.randomUUID();
        RepairRequest failed = request(id);
        when(repository.findById(id)).thenReturn(Optional.of(failed));

        service.markAssessmentFailed(failedEvent(id));

        assertThat(failed.getStatus()).isEqualTo(RepairRequestStatus.FAILED);
        verify(repository).saveAndFlush(failed);
        verify(inboxRepository).saveAndFlush(any(RepairRequestEventInboxEntry.class));
        verify(outboxRepository, never()).saveAndFlush(any());
    }

    @Test
    void onlyReadyRequestsCanBeMarkedMatched() {
        RepairRequest pending = request(UUID.randomUUID());
        assertThatThrownBy(() -> pending.transitionTo(RepairRequestStatus.MATCHED))
                .isInstanceOf(RuntimeException.class);
        RepairRequest ready = request(UUID.randomUUID());
        ready.markAssessmentCompleted();
        ready.transitionTo(RepairRequestStatus.MATCHED);
        assertThat(ready.getStatus()).isEqualTo(RepairRequestStatus.MATCHED);
    }

    private RepairRequest request(UUID id) {
        return new RepairRequest(UUID.randomUUID(), UUID.randomUUID());
    }

    private AIRepairAssessmentCompletedEvent completedEvent(UUID id) throws Exception {
        return new AIRepairAssessmentCompletedEvent(
                UUID.randomUUID(),
                AIRepairAssessmentCompletedEvent.EVENT_NAME,
                AIRepairAssessmentCompletedEvent.SCHEMA_VERSION,
                Instant.now(),
                AIRepairAssessmentCompletedEvent.PRODUCER,
                id,
                new AIRepairAssessmentCompletedData(
                        id, UUID.randomUUID(), UUID.randomUUID(), "2",
                        objectMapper.readTree("""
                                {
                                  "faultSummary": "The washer is not draining.",
                                  "possibleCauses": [
                                    {"cause": "Blocked drain filter", "reasoning": "Debris can restrict drainage.", "confidence": 0.8}
                                  ],
                                  "urgency": "MODERATE",
                                  "troubleshootingGuidance": ["Check the drain filter."],
                                  "missingInformation": [],
                                  "followUpQuestions": [],
                                  "recommendedNextSteps": ["Arrange an inspection."],
                                  "safetyWarnings": ["Disconnect power before inspection."],
                                  "confidence": 0.8,
                                  "uncertaintyNotes": "An on-site inspection is required.",
                                  "faultCategory": "DRAINAGE",
                                  "requiredSkills": ["washing-machine-repair", "drainage"]
                                }
                                """)));
    }

    private AIRepairAssessmentFailedEvent failedEvent(UUID id) {
        Instant failedAt = Instant.now();
        return new AIRepairAssessmentFailedEvent(
                UUID.randomUUID(),
                AIRepairAssessmentFailedEvent.EVENT_NAME,
                AIRepairAssessmentFailedEvent.SCHEMA_VERSION,
                failedAt,
                AIRepairAssessmentFailedEvent.PRODUCER,
                id,
                new AIRepairAssessmentFailedData(
                        id, UUID.randomUUID(), "AI_PROVIDER_ERROR", "PROVIDER_CALL",
                        3, 3, true, failedAt));
    }
}
