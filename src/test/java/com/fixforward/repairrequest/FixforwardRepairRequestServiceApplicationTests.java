
package com.fixforward.repairrequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import com.fixforward.repairrequest.client.ProductOwnershipResponse;
import com.fixforward.repairrequest.client.ProductServiceClient;
import com.fixforward.repairrequest.entity.FaultDetails;
import com.fixforward.repairrequest.entity.RepairRequest;
import com.fixforward.repairrequest.entity.RepairRequestStatus;
import com.fixforward.repairrequest.event.AIRepairAssessmentCompletedData;
import com.fixforward.repairrequest.event.AIRepairAssessmentCompletedEvent;
import com.fixforward.repairrequest.exception.InvalidRepairRequestStatusTransitionException;
import com.fixforward.repairrequest.repository.RepairRequestRepository;
import com.fixforward.repairrequest.repository.RepairRequestEventOutboxRepository;
import com.fixforward.repairrequest.service.RepairRequestService;
import com.fixforward.repairrequest.service.RepairRequestAssessmentService;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FixforwardRepairRequestServiceApplicationTests {

    @Container
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:16-alpine")
                    .withDatabaseName("repair_request_test_db")
                    .withUsername("repair_request_test_user")
                    .withPassword("test_only_password");

    @Container
    private static final RabbitMQContainer RABBITMQ =
            new RabbitMQContainer("rabbitmq:4-management");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RepairRequestRepository repairRequestRepository;

    @Autowired
    private RepairRequestService repairRequestService;

    @Autowired
    private RepairRequestEventOutboxRepository eventOutboxRepository;

    @Autowired
    private RepairRequestAssessmentService repairRequestAssessmentService;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    /*
     * Product Service is tested separately in ProductServiceClientTest.
     * Mocking it here keeps these database and HTTP integration tests
     * independent of a running Product Service.
     */
    @MockitoBean
    private ProductServiceClient productServiceClient;

    @DynamicPropertySource
    static void configurePostgreSql(DynamicPropertyRegistry registry) {

        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", () -> "guest");
        registry.add("spring.rabbitmq.password", () -> "guest");

        // Test-only Base64 secret representing 32 bytes.
        // Never use this value outside automated tests.
        registry.add(
                "fixforward.jwt.secret",
                () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
        );
    }

    @BeforeEach
    void productServiceReturnsOwnedProductWithCategory() {
        when(productServiceClient.verifyProductOwnership(any(UUID.class), anyString()))
                .thenAnswer(invocation -> new ProductOwnershipResponse(
                        invocation.getArgument(0),
                        UUID.fromString("11111111-1111-4111-8111-111111111111")));
    }

    // =========================================================
    // DATABASE AND FLYWAY TESTS
    // =========================================================

    @Test
    void contextLoadsAndConnectsToPostgreSql() {

        Integer result = jdbcTemplate.queryForObject(
                "SELECT 1",
                Integer.class
        );

        assertThat(result).isEqualTo(1);
    }

    @Test
    void publishesAndReceivesJsonThroughRabbitMq() {

        Queue queue = new Queue(
                "k4-11-test-" + UUID.randomUUID(),
                false,
                true,
                true
        );
        amqpAdmin.declareQueue(queue);

        Map<String, String> event = new HashMap<>();
        event.put("eventId", "test-event-id");
        event.put("eventType", "test.event");

        rabbitTemplate.convertAndSend("", queue.getName(), event);

        Object received = rabbitTemplate.receiveAndConvert(queue.getName());

        assertThat(received).isInstanceOf(Map.class);
        Map<?, ?> receivedEvent = (Map<?, ?>) received;
        assertThat(receivedEvent.get("eventId")).isEqualTo("test-event-id");
        assertThat(receivedEvent.get("eventType")).isEqualTo("test.event");
    }

    @Test
    void flywayAppliesAllMigrationsAndCreatesExpectedTables() {

        List<String> versions = jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history "
                        + "WHERE version IN ('1', '2', '3', '4', '5', '6') "
                        + "AND success = TRUE ORDER BY installed_rank",
                String.class
        );

        List<String> applicationTables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = current_schema() "
                        + "AND table_type = 'BASE TABLE' "
                        + "AND table_name <> 'flyway_schema_history' "
                        + "ORDER BY table_name",
                String.class
        );

        assertThat(versions).containsExactly("1", "2", "3", "4", "5", "6");

        assertThat(applicationTables)
                .contains("fault_details", "repair_requests", "repair_request_event_inbox",
                        "repair_request_event_outbox", "repair_request_required_skills");

        Integer externalForeignKeyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_constraint c "
                        + "JOIN pg_class t ON t.oid = c.conrelid "
                        + "WHERE t.relname = 'repair_requests' "
                        + "AND c.contype = 'f'",
                Integer.class
        );

        assertThat(externalForeignKeyCount).isZero();
    }

    @Test
    @Transactional
    void persistsRepairRequestAndAssociatedFaultDetails() {

        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        RepairRequest request =
                new RepairRequest(customerId, productId);

        FaultDetails fault = new FaultDetails(
                "Washing machine fills with water but does not drain",
                null,
                null
        );

        request.setFaultDetails(fault);

        entityManager.persist(request);
        entityManager.flush();

        assertThat(request.getId()).isNotNull();
        assertThat(fault.getId()).isNotNull();

        assertThat(request.getCreatedAt()).isNotNull();
        assertThat(request.getUpdatedAt()).isNotNull();
        assertThat(fault.getCreatedAt()).isNotNull();
        assertThat(fault.getUpdatedAt()).isNotNull();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT customer_id FROM repair_requests WHERE id = ?",
                UUID.class,
                request.getId()
        )).isEqualTo(customerId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT product_id FROM repair_requests WHERE id = ?",
                UUID.class,
                request.getId()
        )).isEqualTo(productId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fault_details "
                        + "WHERE repair_request_id = ?",
                Integer.class,
                request.getId()
        )).isEqualTo(1);
    }

    @Test
    @Transactional
    void databaseRejectsDuplicateFaultDetailsForSameRequest() {

        RepairRequest request = new RepairRequest(
                UUID.randomUUID(),
                UUID.randomUUID()
        );

        request.setFaultDetails(new FaultDetails(
                "Original fault description",
                null,
                null
        ));

        entityManager.persist(request);
        entityManager.flush();

        LocalDateTime now = LocalDateTime.now();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO fault_details "
                        + "(id, repair_request_id, fault_description, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                request.getId(),
                "Duplicate fault details",
                Timestamp.valueOf(now),
                Timestamp.valueOf(now)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void databaseRejectsBlankFaultDescription() {

        RepairRequest request = new RepairRequest(
                UUID.randomUUID(),
                UUID.randomUUID()
        );

        entityManager.persist(request);
        entityManager.flush();

        LocalDateTime now = LocalDateTime.now();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO fault_details "
                        + "(id, repair_request_id, fault_description, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                request.getId(),
                "   ",
                Timestamp.valueOf(now),
                Timestamp.valueOf(now)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void databaseRejectsMissingCustomerId() {

        LocalDateTime now = LocalDateTime.now();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO repair_requests "
                        + "(id, customer_id, product_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                null,
                UUID.randomUUID(),
                Timestamp.valueOf(now),
                Timestamp.valueOf(now)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void databaseRejectsMissingProductId() {

        LocalDateTime now = LocalDateTime.now();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO repair_requests "
                        + "(id, customer_id, product_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                Timestamp.valueOf(now),
                Timestamp.valueOf(now)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void faultDetailsUpdateTimestampChangesWhenEntityIsUpdated() {

        RepairRequest request = new RepairRequest(
                UUID.randomUUID(),
                UUID.randomUUID()
        );

        FaultDetails fault = new FaultDetails(
                "Initial fault description",
                null,
                null
        );

        request.setFaultDetails(fault);

        entityManager.persist(request);
        entityManager.flush();

        LocalDateTime baseline =
                LocalDateTime.of(2000, 1, 1, 0, 0);

        jdbcTemplate.update(
                "UPDATE fault_details SET updated_at = ? WHERE id = ?",
                Timestamp.valueOf(baseline),
                fault.getId()
        );

        entityManager.clear();

        FaultDetails reloaded =
                entityManager.find(FaultDetails.class, fault.getId());

        reloaded.setFaultDescription("Updated fault description");

        entityManager.flush();

        assertThat(reloaded.getUpdatedAt()).isAfter(baseline);

        assertThat(reloaded.getFaultDescription())
                .isEqualTo("Updated fault description");
    }

    // =========================================================
    // AUTHENTICATED REPAIR REQUEST CREATION TESTS
    // =========================================================

    @Test
    void createsRepairRequestThroughHttpEndpoint() throws Exception {

        UUID authenticatedCustomerId = UUID.randomUUID();
        UUID spoofedCustomerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        String requestBody = """
                {
                    "customerId": "%s",
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Washing machine is not draining",
                        "errorCode": null,
                        "additionalInformation": "Humming noise"
                    }
                }
                """.formatted(spoofedCustomerId, productId);

        MvcResult result = mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        authenticatedCustomerId.toString()
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode response = objectMapper.readTree(
                result.getResponse().getContentAsString()
        );

        assertThat(response.path("id").asString()).isNotBlank();

        assertThat(response.path("status").asString())
                .isEqualTo("PENDING");

        assertThat(response.path("customerId").asString())
                .isEqualTo(authenticatedCustomerId.toString())
                .isNotEqualTo(spoofedCustomerId.toString());

        assertThat(response.path("productId").asString())
                .isEqualTo(productId.toString());

        assertThat(response.path("faultDetails").path("id").asString())
                .isNotBlank();

        assertThat(response.path("faultDetails")
                .path("faultDescription").asString())
                .isEqualTo("Washing machine is not draining");

        assertThat(response.path("createdAt").asString()).isNotBlank();
        assertThat(response.path("updatedAt").asString()).isNotBlank();

        UUID repairRequestId =
                UUID.fromString(response.path("id").asString());

        UUID persistedCustomerId = jdbcTemplate.queryForObject(
                "SELECT customer_id FROM repair_requests WHERE id = ?",
                UUID.class,
                repairRequestId
        );

        assertThat(persistedCustomerId)
                .isEqualTo(authenticatedCustomerId)
                .isNotEqualTo(spoofedCustomerId);

        // The ownership verification must happen for a successful request.
        verify(productServiceClient)
                .verifyProductOwnership(eq(productId), anyString());
    }

    @Test
    void rejectsRepairRequestWhenProductIsNotOwnedByAuthenticatedCustomer()
            throws Exception {

        UUID authenticatedCustomerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        Integer recordsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Washing machine is not draining",
                        "errorCode": null,
                        "additionalInformation": "Ownership verification test"
                    }
                }
                """.formatted(productId);

        doThrow(new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Product not found or not accessible"
        ))
                .when(productServiceClient)
                .verifyProductOwnership(eq(productId), anyString());

        mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        authenticatedCustomerId.toString()
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isNotFound());

        verify(productServiceClient)
                .verifyProductOwnership(eq(productId), anyString());

        Integer recordsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        // Failed ownership verification must not persist a repair request.
        assertThat(recordsAfter).isEqualTo(recordsBefore);
    }

    @Test
    void rejectsRepairRequestWithBlankFaultDescription() throws Exception {

        Integer recordsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "faultDetails": {
                        "faultDescription": "   ",
                        "errorCode": null,
                        "additionalInformation": null
                    }
                }
                """.formatted(UUID.randomUUID());

        UUID authenticatedCustomerId = UUID.randomUUID();

        MvcResult result = mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        authenticatedCustomerId.toString()
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isBadRequest())
                .andReturn();

        JsonNode response = objectMapper.readTree(
                result.getResponse().getContentAsString()
        );

        assertThat(response.path("message").asString())
                .isEqualTo("Request validation failed");

        assertThat(response.path("fieldErrors").size()).isPositive();

        Integer recordsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        assertThat(recordsAfter).isEqualTo(recordsBefore);
    }

    @Test
    void rejectsDuplicateAttachmentIdsDuringRequestValidation() throws Exception {

        Integer recordsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "faultDetails": {
                        "faultDescription": "Machine is not draining",
                        "errorCode": null,
                        "additionalInformation": null
                    },
                    "attachmentDocumentIds": ["%s", "%s"]
                }
                """.formatted(productId, attachmentId, attachmentId);

        MvcResult result = mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        customerId.toString()
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isBadRequest())
                .andReturn();

        JsonNode response = objectMapper.readTree(
                result.getResponse().getContentAsString()
        );

        assertThat(response.path("fieldErrors")
                .has("attachmentDocumentIds"))
                .isTrue();
        assertThat(response.path("message").asString())
                .isEqualTo("Request validation failed");

        Integer recordsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repair_requests",
                Integer.class
        );

        assertThat(recordsAfter).isEqualTo(recordsBefore);
        verifyNoInteractions(productServiceClient);
    }
    // =========================================================

    // REPAIR REQUEST STATUS TESTS
    // =========================================================

    @Test
    void persistsAndEnforcesRepairRequestStatusTransitions() throws Exception {

        RepairRequest repairRequest = new RepairRequest(
                UUID.randomUUID(),
                UUID.randomUUID()
        );
        repairRequest.setFaultDetails(new FaultDetails(
                "Machine is not draining",
                null,
                null
        ));

        RepairRequest savedRequest =
                repairRequestRepository.saveAndFlush(repairRequest);

        assertThat(savedRequest.getStatus())
                .isEqualTo(RepairRequestStatus.PENDING);

        assertThat(repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.RETRYING
        ).status()).isEqualTo(RepairRequestStatus.RETRYING);

        assertThat(repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.PENDING
        ).status()).isEqualTo(RepairRequestStatus.PENDING);

        assertThat(repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.PENDING
        ).status()).isEqualTo(RepairRequestStatus.PENDING);

        assertThatThrownBy(() -> repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.READY_FOR_MATCHING
        )).isInstanceOf(InvalidRepairRequestStatusTransitionException.class);

        repairRequestAssessmentService.markAssessmentCompleted(
                new AIRepairAssessmentCompletedEvent(
                        UUID.randomUUID(),
                        AIRepairAssessmentCompletedEvent.EVENT_NAME,
                        AIRepairAssessmentCompletedEvent.SCHEMA_VERSION,
                        Instant.now(),
                        AIRepairAssessmentCompletedEvent.PRODUCER,
                        savedRequest.getId(),
                        new AIRepairAssessmentCompletedData(
                                savedRequest.getId(),
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "2",
                                objectMapper.readTree("""
                                        {
                                          "faultSummary": "The washing machine may have a restricted drain path.",
                                          "possibleCauses": [
                                            {"cause": "Blocked filter", "reasoning": "Debris can restrict drainage.", "confidence": 0.8}
                                          ],
                                          "urgency": "MODERATE",
                                          "troubleshootingGuidance": ["Check the drain filter."],
                                          "missingInformation": [],
                                          "followUpQuestions": [],
                                          "recommendedNextSteps": ["Arrange an inspection."],
                                          "safetyWarnings": ["Disconnect power before inspection."],
                                          "confidence": 0.8,
                                          "uncertaintyNotes": "An on-site inspection is required.",
                                          "faultCategory": "PLUMBING",
                                          "requiredSkills": ["appliance diagnostics"]
                                        }
                                        """))));
        assertThat(repairRequestRepository.findById(savedRequest.getId())
                .orElseThrow().getStatus())
                .isEqualTo(RepairRequestStatus.READY_FOR_MATCHING);
        var customerResponse = repairRequestService.getCustomerRepairRequest(
                savedRequest.getCustomerId(), savedRequest.getId());
        assertThat(customerResponse.aiAssessment()).isNotNull();
        assertThat(customerResponse.aiAssessment().summary().path("faultSummary").asString())
                .isEqualTo("The washing machine may have a restricted drain path.");
        assertThat(customerResponse.aiAssessment().summary().has("requiredSkills")).isFalse();

        var readinessOutbox = eventOutboxRepository
                .findByEventTypeAndRepairRequestId(
                        "RepairRequestReadyForMatching", savedRequest.getId())
                .orElseThrow();
        assertThat(readinessOutbox.getEventId()).isNotNull();
        assertThat(readinessOutbox.getPublishedAt()).isNull();
        assertThat(readinessOutbox.getEventPayload().path("eventType").asString())
                .isEqualTo("RepairRequestReadyForMatching");
        assertThat(readinessOutbox.getEventPayload().path("assessmentId").asString())
                .isNotBlank();

        assertThat(repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.MATCHED
        ).status()).isEqualTo(RepairRequestStatus.MATCHED);

        assertThatThrownBy(() -> repairRequestService.updateStatus(
                savedRequest.getId(),
                RepairRequestStatus.RETRYING
        ))
                .isInstanceOf(
                        InvalidRepairRequestStatusTransitionException.class
                );

        String persistedStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM repair_requests WHERE id = ?",
                String.class,
                savedRequest.getId()
        );

        assertThat(persistedStatus).isEqualTo("MATCHED");
    }

    // =========================================================
    // AUTHENTICATION AND AUTHORIZATION TESTS
    // =========================================================

    @Test
    void rejectsRepairRequestCreationWithoutAuthentication() throws Exception {

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Machine is not working",
                        "errorCode": null,
                        "additionalInformation": null
                    }
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(
                post("/api/v1/repair-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsRepairRequestCreationForNonCustomerRole() throws Exception {

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Machine is not working",
                        "errorCode": null,
                        "additionalInformation": null
                    }
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        UUID.randomUUID().toString()
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_PROVIDER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsAuthenticatedTokenWithoutUserIdClaim() throws Exception {

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Machine is not working",
                        "errorCode": null,
                        "additionalInformation": null
                    }
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsAuthenticatedTokenWithInvalidUserIdClaim() throws Exception {

        String requestBody = """
                {
                    "productId": "%s",
                    "requestedAppointmentStart": "2030-01-01T10:00:00Z",
                    "requestedAppointmentEnd": "2030-01-01T12:00:00Z",
                    "serviceLocation": {
                        "city": "Hyderabad",
                        "state": "Telangana",
                        "postalCode": "500001",
                        "country": "IN"
                    },
                    "faultDetails": {
                        "faultDescription": "Machine is not working",
                        "errorCode": null,
                        "additionalInformation": null
                    }
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(
                post("/api/v1/repair-requests")
                        .with(jwt()
                                .jwt(token -> token.claim(
                                        "userId",
                                        "not-a-valid-uuid"
                                ))
                                .authorities(
                                        new SimpleGrantedAuthority("ROLE_CUSTOMER")
                                ))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
        )
                .andExpect(status().isUnauthorized());
    }
}
