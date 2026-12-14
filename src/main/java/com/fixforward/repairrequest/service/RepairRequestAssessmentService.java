package com.fixforward.repairrequest.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fixforward.repairrequest.entity.RepairRequest;
import com.fixforward.repairrequest.entity.RepairRequestEventInboxEntry;
import com.fixforward.repairrequest.entity.RepairRequestEventOutboxEntry;
import com.fixforward.repairrequest.entity.RepairRequestStatus;
import com.fixforward.repairrequest.event.AIRepairAssessmentCompletedEvent;
import com.fixforward.repairrequest.event.AIRepairAssessmentFailedEvent;
import com.fixforward.repairrequest.event.RepairRequestReadyForMatchingEvent;
import com.fixforward.repairrequest.repository.RepairRequestEventInboxRepository;
import com.fixforward.repairrequest.repository.RepairRequestEventOutboxRepository;
import com.fixforward.repairrequest.repository.RepairRequestRepository;

@Service
public class RepairRequestAssessmentService {
    private final RepairRequestRepository repairRequestRepository;
    private final RepairRequestEventInboxRepository inboxRepository;
    private final RepairRequestEventOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public RepairRequestAssessmentService(
            RepairRequestRepository repairRequestRepository,
            RepairRequestEventInboxRepository inboxRepository,
            RepairRequestEventOutboxRepository outboxRepository,
            ObjectMapper objectMapper) {
        this.repairRequestRepository = repairRequestRepository;
        this.inboxRepository = inboxRepository;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void markAssessmentCompleted(AIRepairAssessmentCompletedEvent event) {
        if (inboxRepository.existsById(event.eventId())) return;

        UUID repairRequestId = event.data().repairRequestId();
        RepairRequest repairRequest = repairRequestRepository.findById(repairRequestId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Repair request not found for completed AI assessment"));

        RepairRequestStatus currentStatus = repairRequest.getStatus();
        if (currentStatus == RepairRequestStatus.PENDING
                || currentStatus == RepairRequestStatus.RETRYING) {
            if (!"2".equals(event.data().assessmentSchemaVersion())) {
                throw new IllegalArgumentException("Unsupported repair assessment schema version for matching readiness.");
            }
            AssessmentMatchingHints hints = extractMatchingHints(event.data().assessment());
            repairRequest.recordAssessment(
                    event.data().assessmentId(),
                    event.data().assessmentSchemaVersion(),
                    event.data().assessment(),
                    event.occurredAt(),
                    hints.faultCategory(),
                    hints.requiredSkills());
            repairRequest.markAssessmentCompleted();
            repairRequestRepository.saveAndFlush(repairRequest);
            saveReadyForMatchingOutbox(repairRequestId, event.data().assessmentId());
        }

        inboxRepository.saveAndFlush(new RepairRequestEventInboxEntry(
                event.eventId(), event.eventName(), Instant.now()));
    }

    @Transactional
    public void markAssessmentFailed(AIRepairAssessmentFailedEvent event) {
        if (inboxRepository.existsById(event.eventId())) return;

        UUID repairRequestId = event.data().repairRequestId();
        RepairRequest repairRequest = repairRequestRepository.findById(repairRequestId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Repair request not found for failed AI assessment"));

        RepairRequestStatus currentStatus = repairRequest.getStatus();
        if (currentStatus == RepairRequestStatus.PENDING
                || currentStatus == RepairRequestStatus.RETRYING) {
            repairRequest.transitionTo(RepairRequestStatus.FAILED);
            repairRequestRepository.saveAndFlush(repairRequest);
        }

        inboxRepository.saveAndFlush(new RepairRequestEventInboxEntry(
                event.eventId(), event.eventName(), Instant.now()));
    }

    private AssessmentMatchingHints extractMatchingHints(JsonNode assessment) {
        if (assessment == null || !assessment.isObject()) {
            return new AssessmentMatchingHints(null, List.of());
        }

        String faultCategory = textOrNull(assessment.get("faultCategory"));
        List<String> requiredSkills = new ArrayList<>();
        JsonNode skills = assessment.get("requiredSkills");
        if (skills != null && skills.isArray()) {
            for (JsonNode skill : skills) {
                String value = skill == null ? null : skill.asString();
                if (value != null && !value.isBlank() && value.length() <= 100) {
                    requiredSkills.add(value.trim());
                }
            }
        }
        return new AssessmentMatchingHints(faultCategory, requiredSkills.stream().distinct().toList());
    }

    private String textOrNull(JsonNode value) {
        if (value == null || !value.isString()) return null;
        String text = value.asString();
        return text == null || text.isBlank() || text.length() > 100 ? null : text.trim();
    }

    private void saveReadyForMatchingOutbox(UUID repairRequestId, UUID assessmentId) {
        Instant occurredAt = Instant.now();
        RepairRequestReadyForMatchingEvent event = new RepairRequestReadyForMatchingEvent(
                UUID.randomUUID(),
                RepairRequestReadyForMatchingEvent.EVENT_TYPE,
                RepairRequestReadyForMatchingEvent.SCHEMA_VERSION,
                occurredAt,
                repairRequestId,
                assessmentId);

        outboxRepository.saveAndFlush(new RepairRequestEventOutboxEntry(
                event.eventId(),
                event.eventType(),
                RepairRequestReadyForMatchingEvent.ROUTING_KEY,
                repairRequestId,
                objectMapper.valueToTree(event),
                occurredAt));
    }

    private record AssessmentMatchingHints(String faultCategory, List<String> requiredSkills) {}
}
