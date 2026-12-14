package com.fixforward.repairrequest.entity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fixforward.repairrequest.exception.InvalidRepairRequestStatusTransitionException;

@Entity
@Table(name = "repair_requests", indexes = {
        @Index(name = "idx_repair_requests_customer_id", columnList = "customer_id"),
        @Index(name = "idx_repair_requests_product_id", columnList = "product_id")
})
public class RepairRequest {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(name = "product_category_id")
    private UUID productCategoryId;

    @Column(name = "service_city", length = 100)
    private String serviceCity;

    @Column(name = "service_state", length = 100)
    private String serviceState;

    @Column(name = "service_postal_code", length = 20)
    private String servicePostalCode;

    @Column(name = "service_country", length = 2)
    private String serviceCountry;

    @Column(name = "requested_appointment_start")
    private Instant requestedAppointmentStart;

    @Column(name = "requested_appointment_end")
    private Instant requestedAppointmentEnd;

    @Column(name = "assessment_id")
    private UUID assessmentId;

    @Column(name = "assessment_schema_version", length = 20)
    private String assessmentSchemaVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "assessment_payload", columnDefinition = "jsonb")
    private JsonNode assessmentPayload;

    @Column(name = "assessment_generated_at")
    private Instant assessmentGeneratedAt;

    @Column(name = "fault_category", length = 100)
    private String faultCategory;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "repair_request_required_skills",
            joinColumns = @JoinColumn(name = "repair_request_id", nullable = false,
                    foreignKey = @ForeignKey(name = "fk_repair_request_required_skills_request")))
    @Column(name = "skill_name", nullable = false, length = 100)
    @OrderColumn(name = "skill_order")
    private List<String> requiredSkills = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private RepairRequestStatus status = RepairRequestStatus.PENDING;

    @OneToOne(mappedBy = "repairRequest", fetch = FetchType.LAZY,
            cascade = CascadeType.ALL, orphanRemoval = true)
    private FaultDetails faultDetails;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "repair_request_attachments",
            joinColumns = @JoinColumn(name = "repair_request_id", nullable = false,
                    foreignKey = @ForeignKey(name = "fk_repair_request_attachments_repair_request")),
            uniqueConstraints = @UniqueConstraint(name = "uk_repair_request_attachment_document",
                    columnNames = {"repair_request_id", "document_id"}))
    @Column(name = "document_id", nullable = false)
    @OrderColumn(name = "attachment_order")
    private List<UUID> attachmentDocumentIds = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public RepairRequest() {}

    public RepairRequest(UUID customerId, UUID productId) {
        this.customerId = customerId;
        this.productId = productId;
    }

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() { updatedAt = LocalDateTime.now(); }

    public void setProductCategoryId(UUID productCategoryId) {
        this.productCategoryId = productCategoryId;
    }

    public void setServiceLocation(String city, String state, String postalCode, String country) {
        this.serviceCity = city;
        this.serviceState = state;
        this.servicePostalCode = postalCode;
        this.serviceCountry = country;
    }

    public void setRequestedAppointmentWindow(Instant start, Instant end) {
        if (start == null || end == null || !end.isAfter(start)) {
            throw new IllegalArgumentException("A valid requested appointment window is required.");
        }
        this.requestedAppointmentStart = start;
        this.requestedAppointmentEnd = end;
    }

    public void recordAssessment(
            UUID assessmentId,
            String assessmentSchemaVersion,
            JsonNode assessmentPayload,
            Instant assessmentGeneratedAt,
            String faultCategory,
            List<String> requiredSkills) {
        if (assessmentId == null || assessmentSchemaVersion == null || assessmentSchemaVersion.isBlank()
                || assessmentPayload == null || !assessmentPayload.isObject() || assessmentGeneratedAt == null) {
            throw new IllegalArgumentException("A valid completed assessment is required.");
        }
        this.assessmentId = assessmentId;
        this.assessmentSchemaVersion = assessmentSchemaVersion;
        this.assessmentPayload = assessmentPayload.deepCopy();
        this.assessmentGeneratedAt = assessmentGeneratedAt;
        this.faultCategory = faultCategory;
        this.requiredSkills.clear();
        if (requiredSkills != null) this.requiredSkills.addAll(requiredSkills);
    }

    public UUID getId() { return id; }
    public UUID getCustomerId() { return customerId; }
    public UUID getProductId() { return productId; }
    public UUID getProductCategoryId() { return productCategoryId; }
    public String getServiceCity() { return serviceCity; }
    public String getServiceState() { return serviceState; }
    public String getServicePostalCode() { return servicePostalCode; }
    public String getServiceCountry() { return serviceCountry; }
    public Instant getRequestedAppointmentStart() { return requestedAppointmentStart; }
    public Instant getRequestedAppointmentEnd() { return requestedAppointmentEnd; }
    public UUID getAssessmentId() { return assessmentId; }
    public String getAssessmentSchemaVersion() { return assessmentSchemaVersion; }
    public JsonNode getAssessmentPayload() {
        return assessmentPayload == null ? null : assessmentPayload.deepCopy();
    }
    public Instant getAssessmentGeneratedAt() { return assessmentGeneratedAt; }
    public String getFaultCategory() { return faultCategory; }
    public List<String> getRequiredSkills() { return requiredSkills; }
    public RepairRequestStatus getStatus() { return status; }

    public void transitionTo(RepairRequestStatus nextStatus) {
        if (status == nextStatus) return;
        if (!status.canTransitionTo(nextStatus)) {
            throw new InvalidRepairRequestStatusTransitionException(status, nextStatus);
        }
        status = nextStatus;
    }

    public void markAssessmentCompleted() {
        if (status != RepairRequestStatus.PENDING && status != RepairRequestStatus.RETRYING) {
            throw new InvalidRepairRequestStatusTransitionException(
                    status, RepairRequestStatus.READY_FOR_MATCHING);
        }
        status = RepairRequestStatus.READY_FOR_MATCHING;
    }

    public FaultDetails getFaultDetails() { return faultDetails; }

    public void setFaultDetails(FaultDetails faultDetails) {
        this.faultDetails = faultDetails;
        if (faultDetails != null) faultDetails.attachTo(this);
    }

    public List<UUID> getAttachmentDocumentIds() { return attachmentDocumentIds; }

    public void setAttachmentDocumentIds(List<UUID> attachmentDocumentIds) {
        this.attachmentDocumentIds.clear();
        if (attachmentDocumentIds != null) this.attachmentDocumentIds.addAll(attachmentDocumentIds);
    }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
