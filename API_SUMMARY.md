# Healthcare Staffing CQRS Platform - API Integration Summary

## Overview
This document provides a comprehensive API reference for integrating with the Healthcare Staffing CQRS platform. The system follows a strict CQRS architecture with separate read and write operations distributed across multiple microservices.

## Service Architecture

### Write Services (Command Side)
- **Booking Service**: Port 8001 - `/api/bookings`
- **Carer Service**: Port 8002 - `/api/carers`

### Read Services (Query Side)
- **Read API Service**: Port 8004 - `/api/read`

## Base URLs
```
Booking Service:     http://localhost:8001
Carer Service:       http://localhost:8002
Read API Service:    http://localhost:8004
```

---

## 🏥 Booking Management API (Write Operations)

### Create Booking
```http
POST /api/bookings
Content-Type: application/json

{
  "facilityId": "uuid",
  "shift": "Day Shift",
  "startTime": "2025-08-20T09:00:00",
  "endTime": "2025-08-20T17:00:00",
  "grade": "RN",
  "hourlyRate": 35.00,
  "location": "London",
  "specialRequirements": "ICU experience required",
  "requiredQualifications": ["BLS", "First Aid"]
}
```

**Response**: `201 Created`
```json
{
  "id": "uuid",
  "facilityId": "uuid",
  "shift": "Day Shift",
  "startTime": "2025-08-20T09:00:00",
  "endTime": "2025-08-20T17:00:00",
  "grade": "RN",
  "hourlyRate": 35.00,
  "location": "London",
  "specialRequirements": "ICU experience required",
  "requiredQualifications": ["BLS", "First Aid"],
  "status": "OPEN",
  "createdAt": "2025-08-19T10:30:00"
}
```

### Update Booking
```http
PUT /api/bookings/{bookingId}
Content-Type: application/json

{
  "updates": {
    "shift": "Day Shift",
    "startTime": "2025-08-20T09:00:00",
    "endTime": "2025-08-20T17:00:00",
    "location": "Manchester",
    "grade": "HCA",
    "hourlyRate": 32.00,
    "specialRequirements": "ICU experience preferred",
    "requiredQualifications": ["First Aid", "Manual Handling"]
  },
  "modificationReason": "Client requirements changed"
}
```

**Response**: `200 OK` (Returns updated `BookingResponse`)

- **State guard**: Only permitted while the booking is `OPEN`. Attempting to update a `BOOKED`, `CANCELLED`, or `COMPLETED` booking returns `409 Conflict`.
- **Time validation**: `startTime` and `endTime` may be updated independently or together, provided the resulting `endTime` is strictly after `startTime` (`400 Bad Request` otherwise).
- **Hourly rate**: Use a JSON number with at most two non-zero decimal places and at most 38 digits including the two decimal places (`400 Bad Request` otherwise).
- **Consumer-first rollout**: Read projections update asynchronously and may lag or fail. When upgrading an existing deployment, deploy `view-maintenance-service` **before** `booking-service` and `carer-service` emit numeric `hourlyRate`, `startTime`/`endTime`, `BookingCompleted`, `BookingCancelled.previouslyAssignedCarerId`, or carer `status` updates; older consumers ignore status/time changes or fail to deserialize `BookingCompleted`.

### Assign Carer to Booking
```http
POST /api/bookings/{bookingId}/book
Content-Type: application/json

{
  "carerId": "uuid",
  "bookedBy": "scheduler@hospital.com"
}
```

**Response**: `204 No Content` (Only permitted when booking status is `OPEN`; returns `409 Conflict` from `BOOKED`, `CANCELLED`, or `COMPLETED`, or on concurrent optimistic-locking modification. Supports optional `Idempotency-Key` header — `1-128` chars of `[A-Za-z0-9._:-]` — for safe retry replay without duplicate events; reusing a key with different parameters returns `409 Conflict`, and the key is stored as the booking's `assignment_token`.)

### Cancel Booking
```http
POST /api/bookings/{bookingId}/cancel
Content-Type: application/json

{
  "cancellationReason": "Shift no longer required",
  "cancelledBy": "manager@hospital.com"
}
```

**Response**: `204 No Content` (Permitted from `OPEN` or `BOOKED`; returns `409 Conflict` from `CANCELLED` or `COMPLETED`. Clears `assignedCarerId` on the booking record and preserves `previouslyAssignedCarerId` on the emitted `BookingCancelled` event for downstream reconciliation.)

### Carer Pullout
```http
POST /api/bookings/{bookingId}/pullout
Content-Type: application/json

{
  "carerId": "uuid",
  "pulloutReason": "Family emergency",
  "pulloutBy": "carer@example.com"
}
```

**Response**: `204 No Content` (Only permitted when booking status is `BOOKED` and `carerId` matches `assignedCarerId`; returns `409 Conflict` otherwise. Transitions the booking back to `OPEN` and clears `assignedCarerId` and `assignment_token`. Supports optional `Idempotency-Key` for safe retry replay and optional `X-Assignment-Token` to guard rollback compensation against undoing a newer assignment for the same carer.)

### Complete Booking
```http
POST /api/bookings/{bookingId}/complete
```

**Response**: `200 OK` (Returns updated `BookingResponse` with `status: "COMPLETED"` and preserved `assignedCarerId`; only permitted from `BOOKED`, returning `409 Conflict` otherwise. Emits `BookingCompleted` so read projections remove the completed shift. Worked-hours confirmation and completion-time rules are tracked in `PF-29`.)

### Get Booking Details
```http
GET /api/bookings/{bookingId}
```

**Response**: `200 OK` (Returns booking object)

### Get All Bookings (Paginated)
```http
GET /api/bookings?page=0&size=20
```

**Response**: `200 OK` (Returns a paginated `PageResponse<BookingResponse>` envelope; `page >= 0`, `1 <= size <= 100`, sorted by `createdAt DESC, id ASC`)
```json
{
  "content": [
    {
      "id": "uuid",
      "facilityId": "uuid",
      "shift": "Day Shift",
      "status": "OPEN"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

---

## 👨‍⚕️ Carer Management API (Write Operations)

### Create Carer
```http
POST /api/carers
Content-Type: application/json

{
  "firstName": "John",
  "lastName": "Smith",
  "email": "john.smith@example.com",
  "phone": "+44123456789",
  "location": "London",
  "grade": "RN",
  "qualifications": ["BLS", "First Aid", "ICU"],
  "visaStatus": "CITIZEN",
  "maxTravelDistance": 50
}
```

**Response**: `201 Created`
```json
{
  "id": "uuid",
  "firstName": "John",
  "lastName": "Smith",
  "email": "john.smith@example.com",
  "phone": "+44123456789",
  "location": "London",
  "grade": "RN",
  "qualifications": ["BLS", "First Aid", "ICU"],
  "visaStatus": "CITIZEN",
  "maxTravelDistance": 50,
  "createdAt": "2025-08-19T10:30:00"
}
```

### Update Carer
```http
PUT /api/carers/{carerId}
Content-Type: application/json

{
  "updates": {
    "grade": "Senior RN",
    "qualifications": ["BLS", "First Aid", "ICU", "Advanced Life Support"],
    "maxTravelDistance": 75
  },
  "updateReason": "Qualification upgrade completed"
}
```

**Response**: `200 OK` (Returns updated carer object)

### Update Carer Status
```http
PUT /api/carers/{carerId}/status
Content-Type: application/json

{
  "status": "SUSPENDED",
  "reason": "Compliance review pending"
}
```

**Response**: `200 OK` (Returns updated `CarerResponse`; allowed values: `ACTIVE`, `INACTIVE`, `SUSPENDED`. Also supported via `updates.status` on `PUT /api/carers/{carerId}`.)

- **Availability rules**: Non-`ACTIVE` carers cannot have new availability blocks created (`409 Conflict` from `PUT /api/carers/{carerId}/availability/block`), while unblocking existing availability blocks remains permitted so pullout and cancellation cleanup can complete. Both block and unblock endpoints accept an optional `Idempotency-Key` header (`1-128` chars of `[A-Za-z0-9._:-]`) backed by `carer_idempotency_records` for safe retry replay (`409 Conflict` on key reuse with different parameters). Availability windows use half-open `[startTime, endTime)` semantics (back-to-back shifts where one ends exactly when the next starts are allowed), serialized per carer row (bounded by `lock_timeout=3s` / `statement_timeout=4s`, returning `409 Conflict` on lock timeout, overlap, or concurrent modification) and enforced by a PostgreSQL `EXCLUDE USING gist` constraint. Avoid mixed-version `booking-service`/`carer-service` writer pools during `V3`/`V4`/`V5` rollout so older writers cannot bypass `@Version`, row locking, or idempotency records.
- **Orchestrated assignment (`POST /api/booking-orchestration/assign-carer` & `POST /api/booking-orchestration/remove-carer`)**: Assignment requires only `{ "bookingId", "carerId", "bookedBy" }`. Optional legacy `startTime`/`endTime` fields are accepted and ignored (including range validation). Both endpoints accept an optional `Idempotency-Key` header (`1-96` chars of `[A-Za-z0-9._:-]`; generated automatically if omitted) and derive deterministic sub-operation keys (`:book`, `:block`, `:pullout`, `:unblock`, `:rollback-unblock`, `:rollback-pullout`, `:rollback-book`). Downstream `5xx`/`408`/`429`/timeout errors are retried up to 3 attempts and recorded by Resilience4j circuit breakers; business `4xx` rejections are never retried and never trip circuit breakers.
  - **Idempotent replay semantics & limits:** Replaying a previously committed `Idempotency-Key` on write services returns `204 No Content` as a replay of that previously accepted request (without re-checking subsequent state changes and without re-emitting Kafka events — atomic event publication requires the transactional outbox in `#1`, and key retention/pruning is tracked with `#9`/`#66`). At the orchestrator, client-supplied `Idempotency-Key` values are **single-use once a phase commits and compensates**: after any failed/compensated orchestration (`409` or `5xx`), callers must generate a fresh `Idempotency-Key` for a new attempt (re-sending the same key replays the original `:book` record without re-booking and returns `409 Conflict` at Phase 1b; full client-keyed saga replay belongs to `#9`).
  - **Uncertain-outcome & compensation semantics:** During assignment, uncertain Phase 1 `5xx`/timeout failures attempt a tokenized cleanup `pulloutCarer` (`X-Assignment-Token`), and uncertain Phase 2 `5xx`/timeout failures attempt a cleanup `unblockAvailability` (`204` or `404`) before tokenized rollback; any failed cleanup surfaces `500` with `outcome=UNKNOWN`. During removal, `unblockAvailability` returning `404` is treated as satisfied (`200 OK`, no re-book), while uncertain `5xx`/timeout failures on Phase 1 pullout or Phase 2 unblock surface `500` with `outcome=UNKNOWN` without blindly re-booking. Known pre-pilot boundaries tracked in `#9` (`RM-11`): a cleanup `409` cannot prevent a still-in-flight timed-out `/book` from committing after cleanup, `carer-service` `404` covers both missing carer and missing block, and `carer-service` lock-timeout `409` is treated as non-retryable per `#8`. Retries do not make cross-service orchestration atomic.
- **Consumer-first rollout & cache upgrade**: Deploy `view-maintenance-service` before enabling status changes so `CarerUpdated` status changes update projections while preserving `CarerData` and existing `BOOKED` shifts. Legacy Redis `CarerData` entries without a `status` field default to `ACTIVE` (explicit `null` is rejected as ineligible), while write-side `blockAvailability` always enforces authoritative PostgreSQL `Carer.status`. If pre-existing database rows were manually set to `INACTIVE`/`SUSPENDED` out-of-band, flush Redis projections or wait for the 24h TTL to expire until automated rebuild/backfill lands.

### Update Carer Availability
```http
POST /api/carers/{carerId}/availability
Content-Type: application/json

{
  "availabilitySlots": [
    {
      "date": "2025-08-20",
      "startTime": "09:00",
      "endTime": "17:00",
      "shiftType": "Day Shift"
    },
    {
      "date": "2025-08-21",
      "startTime": "21:00",
      "endTime": "09:00",
      "shiftType": "Night Shift"
    }
  ]
}
```

**Response**: `204 No Content`

### Get Carer Details
```http
GET /api/carers/{carerId}
```

**Response**: `200 OK` (Returns carer object)

### Get All Carers (Paginated)
```http
GET /api/carers?page=0&size=20
```

**Response**: `200 OK` (Returns a paginated `PageResponse<CarerResponse>` envelope; `page >= 0`, `1 <= size <= 100`, sorted by `createdAt DESC, id ASC`)
```json
{
  "content": [
    {
      "id": "uuid",
      "firstName": "John",
      "lastName": "Smith",
      "grade": "RN"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### Get Carer Availability
```http
GET /api/carers/{carerId}/availability?fromDate=2025-08-20&toDate=2025-08-27
```

**Response**: `200 OK`
```json
[
  {
    "id": "uuid",
    "carerId": "uuid",
    "date": "2025-08-20",
    "startTime": "09:00",
    "endTime": "17:00",
    "shiftType": "Day Shift",
    "available": true
  }
]
```

---

## 📊 Read API (Query Operations)

### Get Eligible Carers for Shift
```http
GET /api/read/shift/{shiftId}/eligible-carers
GET /api/read/shift/{shiftId}/eligible-carers?maxDistance=30
GET /api/read/shift/{shiftId}/eligible-carers?sortByDistance=true
```

**Response**: `200 OK`
```json
[
  {
    "carerId": "uuid",
    "firstName": "John",
    "lastName": "Smith",
    "email": "john.smith@example.com",
    "phone": "+44123456789",
    "location": "London",
    "grade": "RN",
    "qualifications": ["BLS", "First Aid", "ICU"],
    "visaStatus": "CITIZEN",
    "maxTravelDistance": 50,
    "distanceKm": 12.5,
    "available": true
  }
]
```

### Get Eligible Carers by Grade
```http
GET /api/read/shift/{shiftId}/eligible-carers/grade/{grade}
```

### Get Eligible Shifts for Carer
```http
GET /api/read/carer/{carerId}/eligible-shifts
GET /api/read/carer/{carerId}/eligible-shifts?maxDistance=30
GET /api/read/carer/{carerId}/eligible-shifts?sortByDistance=true
```

**Response**: `200 OK`
```json
[
  {
    "bookingId": "uuid",
    "facilityId": "uuid",
    "facilityName": "City Hospital",
    "shift": "Day Shift",
    "startTime": "2025-08-20T09:00:00",
    "endTime": "2025-08-20T17:00:00",
    "grade": "RN",
    "hourlyRate": 35.00,
    "location": "London",
    "specialRequirements": "ICU experience required",
    "requiredQualifications": ["BLS", "First Aid"],
    "status": "OPEN",
    "distanceKm": 12.5
  }
]
```

### Get Eligible Shifts by Location
```http
GET /api/read/carer/{carerId}/eligible-shifts/location/{location}
```

### Check Carer Eligibility for Shift
```http
GET /api/read/carer/{carerId}/shift/{shiftId}/eligible
```

**Response**: `200 OK`
```json
{
  "carerId": "uuid",
  "shiftId": "uuid",
  "eligible": true
}
```

### Get Counts
```http
GET /api/read/carer/{carerId}/eligible-shifts/count
GET /api/read/shift/{shiftId}/eligible-carers/count
```

**Response**: `200 OK`
```json
{
  "count": 15
}
```

### Health Check
```http
GET /api/read/health
```

**Response**: `200 OK`
```json
{
  "message": "Read API Service is healthy",
  "timestamp": 1692441600000
}
```

---

## 📋 Data Models

### Booking Object
```json
{
  "id": "uuid",
  "facilityId": "uuid",
  "shift": "string",
  "startTime": "iso-datetime",
  "endTime": "iso-datetime",
  "grade": "string",
  "hourlyRate": "decimal",
  "location": "string",
  "specialRequirements": "string",
  "requiredQualifications": ["string"],
  "status": "OPEN|BOOKED|CANCELLED|COMPLETED",
  "assignedCarerId": "uuid|null",
  "createdAt": "iso-datetime",
  "updatedAt": "iso-datetime"
}
```

### Carer Object
```json
{
  "id": "uuid",
  "firstName": "string",
  "lastName": "string",
  "email": "string",
  "phone": "string",
  "location": "string",
  "grade": "string",
  "qualifications": ["string"],
  "visaStatus": "CITIZEN|SETTLED|VISA_REQUIRED",
  "maxTravelDistance": "integer",
  "status": "ACTIVE|INACTIVE|SUSPENDED",
  "createdAt": "iso-datetime",
  "updatedAt": "iso-datetime"
}
```

### EligibleCarerDto
```json
{
  "carerId": "uuid",
  "firstName": "string",
  "lastName": "string",
  "email": "string",
  "phone": "string",
  "location": "string",
  "grade": "string",
  "qualifications": ["string"],
  "visaStatus": "string",
  "maxTravelDistance": "integer",
  "distanceKm": "double",
  "available": "boolean"
}
```

### EligibleShiftDto
```json
{
  "bookingId": "uuid",
  "facilityId": "uuid",
  "facilityName": "string",
  "shift": "string",
  "startTime": "iso-datetime",
  "endTime": "iso-datetime",
  "grade": "string",
  "hourlyRate": "decimal",
  "location": "string",
  "specialRequirements": "string",
  "requiredQualifications": ["string"],
  "status": "string",
  "distanceKm": "double"
}
```

---

## 🚫 Error Handling

### HTTP Status Codes
- `200 OK` - Successful GET request
- `201 Created` - Successful POST request (resource created)
- `204 No Content` - Successful PUT/POST request (no response body)
- `400 Bad Request` - Invalid request data
- `404 Not Found` - Resource not found
- `409 Conflict` - Business rule violation
- `500 Internal Server Error` - Server error

### Error Response Format
```json
{
  "timestamp": "2025-08-19T10:30:00",
  "status": 400,
  "error": "Bad Request",
  "message": "Validation failed",
  "path": "/api/bookings"
}
```

---

## 🔄 Event-Driven Architecture

### Key Events Published
- `CarerCreated` - New carer registered
- `CarerModified` - Carer details updated
- `CarerAvailabilityUpdated` - Availability changed
- `BookingCreated` - New booking created
- `BookingModified` - Booking details updated (including `startTime`/`endTime` on `OPEN` bookings)
- `BookingBooked` - Carer assigned to booking
- `BookingCancelled` - Booking cancelled (includes optional `previouslyAssignedCarerId` when cancelling a `BOOKED` shift)
- `BookingPullout` - Carer pulled out of booking
- `BookingCompleted` - Booked shift marked completed (removes active read projections)

### Event Processing
- Events are processed asynchronously via Kafka
- Read projections are eventually consistent
- All event handlers are idempotent for replay scenarios

---

## 🎯 Business Rules

### Eligibility Criteria
1. **Grade Matching**: Carer grade must match or exceed booking grade
2. **Qualifications**: Carer must possess all required qualifications
3. **Distance**: Booking location within carer's travel distance
4. **Visa Status**: Appropriate visa status for facility requirements
5. **Availability**: Carer available during shift times

### Grade Hierarchy
- `HCA` (Healthcare Assistant)
- `RN` (Registered Nurse)
- `Senior RN`
- `Charge Nurse`

### Visa Status Types
- `CITIZEN` - Full work rights
- `SETTLED` - Permanent residence
- `VISA_REQUIRED` - Work visa needed

---

## 🔧 Integration Guidelines

### Authentication
Currently no authentication required for development environment.
Production deployment should implement:
- JWT token validation
- Role-based access control
- API rate limiting

### Rate Limiting
Recommended limits for production:
- Write operations: 100 requests/minute per client
- Read operations: 1000 requests/minute per client

### Caching Strategy
- Read projections cached in Redis
- Cache TTL: Real-time (event-driven updates)
- Cache invalidation: Automatic via event processing

### Monitoring Endpoints
- Health checks: `/actuator/health` on each service
- Metrics: `/actuator/metrics` on each service
- Kafka UI: http://localhost:9080 (development)
- Redis Commander: http://localhost:9081 (development)

---

## 📈 Performance Characteristics

### Response Times (Development)
- Write operations: < 100ms
- Read operations: < 10ms
- Event processing: < 500ms
- Projection updates: < 1s (eventual consistency)

### Scalability Features
- Stateless services enable horizontal scaling
- Kafka partitioning for high throughput
- Redis clustering for read scaling
- Database read replicas supported

---

## 🛠️ SDK Examples

### Java Integration
```java
// Create booking
BookingRequest request = new BookingRequest();
request.setFacilityId(facilityId);
request.setGrade("RN");
// ... set other fields

RestTemplate restTemplate = new RestTemplate();
ResponseEntity<Booking> response = restTemplate.postForEntity(
    "http://localhost:8001/api/bookings", 
    request, 
    Booking.class
);
```

### JavaScript Integration
```javascript
// Get eligible carers
const response = await fetch(`http://localhost:8004/api/read/shift/${shiftId}/eligible-carers`);
const eligibleCarers = await response.json();
```

### cURL Examples
See individual API sections above for detailed cURL examples.

---

**Last Updated**: August 19, 2025  
**API Version**: 1.0.0  
**Documentation Version**: 1.0.0

For technical support or integration assistance, please refer to the main repository documentation or contact the development team.
