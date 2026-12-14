# Repair Request Service API

## 1. Create Repair Request

Creates a repair request and its associated fault details for the authenticated customer. Supporting repair photographs and videos may optionally be attached through Document Service references.

Before persistence, the service verifies product ownership through Product Service. When attachment IDs are supplied, it also verifies every document through Document Service.

### Endpoint

POST `/api/v1/repair-requests`

### Authentication

Authentication is required.

The client must provide an Identity Service-issued JWT in the Authorization header.

```http
Authorization: Bearer <access-token>
Content-Type: application/json
```

The Repair Request Service:

- Validates Identity-issued RS256 signatures through the configured JWKS endpoint.
- Validates the expected Identity issuer, token expiration, and audience (`fixforward-api` for customers; `fixforward-internal-services` for internal machine tokens).
- Retains HS256 signature and expiration validation only for backward compatibility with legacy customer tokens.
- Requires the `ROLE_CUSTOMER` authority.
- Extracts the customer UUID from the verified `userId` claim.
- Uses that UUID as the persisted `customer_id`.

The API Gateway forwards the original Bearer token unchanged according to the agreed authentication propagation contract.

The customer identity must never be supplied or controlled by the request body.

## 2. Request Body

### Request with attachments

```json
{
  "productId": "660e8400-e29b-41d4-a716-446655440000",
  "requestedAppointmentStart": "2035-06-01T10:00:00Z",
  "requestedAppointmentEnd": "2035-06-01T12:00:00Z",
  "faultDetails": {
    "faultDescription": "Washing machine is not draining",
    "errorCode": null,
    "additionalInformation": "Machine makes a humming noise"
  },
  "serviceLocation": {
    "city": "Hyderabad",
    "state": "Telangana",
    "postalCode": "500001",
    "country": "IN"
  },
  "attachmentDocumentIds": [
    "990e8400-e29b-41d4-a716-446655440000",
    "aa0e8400-e29b-41d4-a716-446655440000"
  ]
}
```

### Request without attachments

The `attachmentDocumentIds` property is optional.

```json
{
  "productId": "660e8400-e29b-41d4-a716-446655440000",
  "requestedAppointmentStart": "2035-06-01T10:00:00Z",
  "requestedAppointmentEnd": "2035-06-01T12:00:00Z",
  "faultDetails": {
    "faultDescription": "Washing machine is not draining",
    "errorCode": null,
    "additionalInformation": "Machine makes a humming noise"
  },
  "serviceLocation": {
    "city": "Hyderabad",
    "state": "Telangana",
    "postalCode": "500001",
    "country": "IN"
  }
}
```

An omitted, null, or empty attachment list represents a repair request without attachments.

### Request fields

| Field | Type | Required | Description |
|---|---|---|---|
| productId | UUID | Yes | Product reference |
| requestedAppointmentStart | ISO-8601 instant | Yes | Requested appointment start; must be in the future |
| requestedAppointmentEnd | ISO-8601 instant | Yes | Requested appointment end; must be in the future and after the start |
| faultDetails | Object | Yes | Fault information |
| faultDetails.faultDescription | String | Yes | Description of the fault |
| faultDetails.errorCode | String | No | Error code, maximum 100 characters |
| faultDetails.additionalInformation | String | No | Additional fault information |\n| serviceLocation | Object | Yes | Location where repair service is required |\n| serviceLocation.city | String | Yes | City, maximum 100 characters |\n| serviceLocation.state | String | Yes | State or region, maximum 100 characters |\n| serviceLocation.postalCode | String | No | Postal code, maximum 20 characters |\n| serviceLocation.country | String | Yes | Two-character country code |
| attachmentDocumentIds | Array of UUID | No | Document Service IDs for repair photographs or videos |

`customerId` is not accepted as an input field. It is derived from the authenticated JWT. `serviceLocation` is mandatory at creation and is the authoritative location used for provider eligibility; it is not inferred from the customer's profile or product metadata.

Attachment IDs must be unique within the request. Null IDs and duplicate IDs are rejected.

## 3. Document Attachment Workflow (K4.7)

The Repair Request Service does not accept multipart files or binary attachment contents.

Files must be uploaded directly to Document Service before the repair request is submitted.

### Step 1 — Upload a document

Document Service endpoint:

```http
POST /api/v1/documents
Authorization: Bearer <original-access-token>
Content-Type: multipart/form-data
```

Multipart fields:

| Field | Type | Required | Description |
|---|---|---|---|
| file | File | Yes | File contents to upload |
| documentType | Enum | Yes | Document classification |
| productId | UUID | No | Optional product metadata reference |

Only these document types are accepted as repair request attachments:

- `REPAIR_PHOTO`
- `REPAIR_VIDEO`

Document Service derives the owner UUID from the authenticated JWT `userId` claim.

A successful upload returns HTTP `201 Created` and document metadata, including:

- `id`
- `ownerId`
- `documentType`
- `uploadStatus`

Use the returned `id` in the repair request's `attachmentDocumentIds` array.

### Step 2 — Verify document metadata

For each supplied document UUID, Repair Request Service calls:

```http
GET /api/v1/documents/{documentId}
Authorization: Bearer <original-access-token>
```

Document Service scopes this lookup to the authenticated owner derived from the forwarded token.

Repair Request Service verifies the returned metadata:

| Property | Required verification |
|---|---|
| id | Must match the requested document UUID |
| ownerId | Must match the authenticated customer UUID |
| documentType | Must be `REPAIR_PHOTO` or `REPAIR_VIDEO` |
| uploadStatus | Must be `COMPLETED` |

A document that is missing or inaccessible to the authenticated customer is rejected.

### Step 3 — Persist document references

After successful Product Service and Document Service verification, Repair Request Service persists:

- The repair request.
- Its fault details.
- The ordered list of attachment document UUIDs.

Attachment references are stored in the local `repair_request_attachments` table.

Repair Request Service does not:

- Store uploaded file bytes.
- Store S3 object keys.
- Query Document Service database tables.
- Create a foreign key into Document Service's database.
- Replace Document Service's file ownership or download authorization.

Document Service remains responsible for document metadata, file contents, private storage, and document downloads.

## 4. Product Ownership Verification

The Repair Request Service must not trust a product UUID merely because it was supplied in the request body.

Before saving a repair request, it calls the Product Service endpoint:

```http
GET /api/products/{productId}
Authorization: Bearer <original-access-token>
```

### Product Service contract

| Property | Contract |
|---|---|
| Method | GET |
| Endpoint | `/api/products/{productId}` |
| Authentication | JWT Bearer token |
| Token propagation | Original caller token forwarded unchanged |
| Successful response | HTTP 200 with Product response containing `id` |
| Missing or non-owned product | HTTP 404 |

Product Service independently validates the JWT and obtains the authenticated customer UUID from its `userId` claim.

Product Service checks the product using the authenticated customer identity and requested product UUID. It returns the product only when it is accessible to that customer.

A missing product and a product owned by another customer are represented by the same not-found response.

## 5. Verification and Persistence Ordering

The service follows this sequence:

1. Authenticate the caller and require the CUSTOMER role.
2. Extract the customer UUID from the verified JWT.
3. Validate the repair request body.
4. Call Product Service with the requested product UUID.
5. Forward the original Bearer token unchanged.
6. Confirm that Product Service returned the requested product ID.
7. Verify each attachment ID through Document Service, forwarding the same original Bearer token.
8. Confirm the returned document ID, owner ID, accepted document type, and completed upload status.
9. Persist the repair request, fault details, and document UUID references.

If product ownership verification or any attachment verification fails, the repair request is not persisted.

Product Service and Document Service HTTP calls are completed before the database persistence service starts its transaction.

## 6. Successful Response

HTTP `201 Created`

```json
{
  "id": "770e8400-e29b-41d4-a716-446655440000",
  "customerId": "550e8400-e29b-41d4-a716-446655440000",
  "productId": "660e8400-e29b-41d4-a716-446655440000",
  "requestedAppointmentStart": "2035-06-01T10:00:00Z",
  "requestedAppointmentEnd": "2035-06-01T12:00:00Z",
  "attachmentDocumentIds": [
    "990e8400-e29b-41d4-a716-446655440000",
    "aa0e8400-e29b-41d4-a716-446655440000"
  ],
  "faultDetails": {
    "id": "880e8400-e29b-41d4-a716-446655440000",
    "faultDescription": "Washing machine is not draining",
    "errorCode": null,
    "additionalInformation": "Machine makes a humming noise"
  },
  "createdAt": "2026-12-04T13:30:00",
  "updatedAt": "2026-12-04T13:30:00"
}
```

When no attachments are supplied, `attachmentDocumentIds` is returned as an empty array.

The response's `customerId` represents the authenticated customer, not a client-supplied value.

The response is returned only after all required downstream verification succeeds and the repair request has been persisted.

## 7. Customer Repair Request History (K4.17)

Both history endpoints require an Identity Service-issued JWT with the CUSTOMER role. The service obtains the customer UUID from the verified `userId` claim; a customer UUID is never accepted as a query parameter or request body field.

### List the authenticated customer's requests

```http
GET /api/v1/repair-requests
Authorization: Bearer <access-token>
```

Returns HTTP `200 OK` and an array of repair request responses, ordered newest first. An empty history returns `[]`.

After a successful AI completion event is persisted, each response includes `aiAssessment` with its ID, schema version, generation time and customer-facing summary. Before completion, `aiAssessment` is `null`. The summary omits matching-only fields such as fault category and required technician skills. Assessment content is advisory and possible causes are unconfirmed.

### Get one request from the authenticated customer's history

```http
GET /api/v1/repair-requests/{repairRequestId}
Authorization: Bearer <access-token>
```

Returns HTTP `200 OK` and the repair request response when it belongs to the authenticated customer. A missing request and a request owned by another customer both return HTTP `404 Not Found`, so the API does not reveal whether another customer's request exists.

The response's optional `aiAssessment` uses the same customer-facing summary shape as the history endpoint.

## 8. Matching eligibility (K4.16)

The service only permits a request to enter `READY_FOR_MATCHING` through the successful AI assessment completion event handler. General status updates cannot move a request from `PENDING` or `RETRYING` to that status. A failed assessment leaves the request in `RETRYING` or `FAILED` according to its failure event. Provider matching must use only requests in `READY_FOR_MATCHING`; the status transition to `MATCHED` is rejected with HTTP `409 Conflict` from every other status.

## 9. Tests and local workflow checks (K4.18 and K4.19)

Run `.\mvnw.cmd --batch-mode verify` from the repository root on Windows, or `./mvnw --batch-mode verify` on Linux or macOS. The test suite checks event-driven status changes, the matching eligibility guard, customer history ownership, attachment verification, and database migrations. Integration tests require Docker because PostgreSQL and RabbitMQ are started with Testcontainers.

For the end-to-end HTTP checks, import the Postman collection and local environment from `postman/`. Configure a real customer token and a product owned by that customer before running successful creation requests. The collection covers health, repair creation, history list/detail, attachment workflows, and an optional local RabbitMQ event simulation. Do not point the event simulation at a production broker.

## 10. Error Responses

### 400 Bad Request

Returned when:

- Request validation fails.
- The request body contains malformed values.
- An attachment document ID is null.
- Duplicate attachment document IDs are supplied.
- A document type other than `REPAIR_PHOTO` or `REPAIR_VIDEO` is attached.

### 401 Unauthorized

Returned when:

- Authentication is missing.
- The JWT is invalid.
- The JWT signature cannot be verified.
- The JWT has expired.
- The authenticated JWT does not contain a valid `userId` UUID.
- Required authentication information is missing for downstream verification.

### 403 Forbidden

Returned when the authenticated identity does not have the required CUSTOMER role.

### 404 Not Found

Returned when:

- Product Service reports that the requested product is not found or is not accessible to the authenticated customer.
- Document Service reports that an attachment is not found or is not accessible to the authenticated customer.
- Returned document ownership does not match the authenticated customer.

The response intentionally does not disclose whether another customer's product or document exists.

### 409 Conflict

Returned when an attachment's upload status is not `COMPLETED`.

### 502 Bad Gateway

Returned when a downstream service rejects the request with an unexpected client error, or returns incomplete, malformed, or unexpected metadata.

### 503 Service Unavailable

Returned when Product Service or Document Service is unavailable, returns a server error, or cannot be reached within the configured connection/read timeout.

A failed product ownership check or attachment verification never creates a repair request.

## 11. Authentication and Identity Contract

The Identity Service issues JWTs containing:

| Claim | Description |
|---|---|
| sub | Authenticated user's email |
| userId | Persisted Identity User UUID |
| roles | User authorities, such as `ROLE_CUSTOMER` |
| iat | Token issuance timestamp |
| exp | Token expiration timestamp |

Identity currently issues RS256 customer tokens with audience `fixforward-api` and RS256 client-credentials tokens with audience `fixforward-internal-services`. Customer and machine issuer values are configured independently to match Identity's `JWT_ISSUER` and `OAUTH2_ISSUER` settings. The Repair Request Service validates both through Identity JWKS with separate issuer and audience validators. Legacy HS256 customer tokens remain accepted only for backward compatibility and are verified with the configured shared secret.

The agreed authentication propagation flow is:

1. Identity Service issues the signed JWT.
2. API Gateway validates the JWT and forwards the original Bearer token.
3. Repair Request Service independently verifies the JWT signature, Identity issuer, expiration and the appropriate customer or machine audience.
4. Repair Request Service checks the CUSTOMER role.
5. Repair Request Service extracts the verified `userId`.
6. Repair Request Service forwards the same Bearer token to Product Service.
7. Product Service independently verifies the token and checks product ownership using `userId`.
8. Repair Request Service forwards the same Bearer token to Document Service for owner-scoped metadata verification.
9. Document Service independently verifies the JWT and obtains the document owner from `userId`.
10. Repair Request Service persists the repair request only after all required verification succeeds.

`JWT_SECRET` is used only for the legacy HS256 compatibility path. Current RS256 customer and machine tokens are validated against the Identity JWKS endpoint and their separate audiences.

## 12. Database and Service Boundaries

- Repair Request Service owns its database and persistence.
- RepairRequest and FaultDetails are persisted transactionally.
- Attachment UUID references are persisted with the repair request.
- Flyway V3 creates the `repair_request_attachments` table.
- The attachment table has a local foreign key to `repair_requests`.
- No foreign key to Document Service is created.
- Customer identity is derived from authenticated JWT claims.
- Product ownership is verified through the Product Service API.
- Document metadata and ownership are verified through the Document Service API.
- Only completed `REPAIR_PHOTO` and `REPAIR_VIDEO` documents are accepted.
- Product, customer, and document identifiers remain external UUID references.
- File contents remain in Document Service private storage.
- RabbitMQ publishing and mandatory AI assessment are not included in K4.7.

## 13. Technology

- Java 21
- Spring Boot 4.2.0
- Spring MVC
- Spring Security
- OAuth2 Resource Server
- JWT / RS256 with Identity JWKS; legacy HS256 compatibility
- Spring RestClient
- Spring Data JPA
- PostgreSQL
- Flyway
- Bean Validation
- PostgreSQL Testcontainers


## 7. Internal provider repair-request details (R9)

Matching Service may call `GET /internal/v1/repair-requests/{repairRequestId}/provider-details` with a service token carrying `SCOPE_matching.read`. This endpoint is not exposed to browser clients or provider JWTs. It returns the request/product/category/assessment references, fault category, required skills, service location, reported fault description, error code, additional information, attachment document IDs and timestamps. It deliberately omits customer ID, name, email, phone and other customer contact information. Matching Service must first verify that the authenticated provider is present in the persisted candidate list before returning this snapshot through the provider inbox. The endpoint is limited to requests in `READY_FOR_MATCHING` or `MATCHED` states.
