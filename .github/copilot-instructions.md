<!-- Use this file to provide workspace-specific custom instructions to Copilot. For more details, visit https://code.visualstudio.com/docs/copilot/copilot-customization#_use-a-githubcopilotinstructionsmd-file -->

# Healthcare Staffing CQRS Platform - Copilot Instructions

Read `AGENTS.md` for the shared agent rules and task-specific skills.

## Project Overview
This is a multi-module Java healthcare staffing platform with separate read and write models. Services use Kafka events and the booking orchestrator also calls write services over HTTP.

## Architecture Principles
- **CQRS Enforced**: Read/write models are completely separate
- **Event-Driven**: Write services publish events via Kafka; some orchestration uses HTTP
- **Asynchronous Reads**: Redis projections can lag or diverge when publication or processing fails
- **Domain Events**: Services publish distinct event types; booking, carer and invitation events use typed, versioned v1 envelopes
- **Read Models**: Redis stores projections for the read API

## Module Structure
- `shared/`: Common DTOs and event classes
- `booking-service/`: Write-side booking management (Port 8001, PostgreSQL)
- `carer-service/`: Write-side carer management (Port 8002, PostgreSQL)  
- `view-maintenance-service/`: Event processor (Port 8003, Redis projections)
- `read-api-service/`: Read-only API (Port 8004, Redis queries)
- `booking-orchestration-service/`: Coordinates booking and carer operations over HTTP (Port 8005)
- `invitation-service/`: Write-side shift invitations (Port 8006, PostgreSQL)
- `dev-auth-server/`: Local-only synthetic identity provider (Port 8009)
- `web/`: React and TypeScript web app for managers and carers (local use only)

## Key Technologies
- Java 25 LTS, Spring Boot 4.2.1 (Jackson 3, Spring Kafka 4, Hibernate 7), Gradle 9.9.4
- Apache Kafka 4 (KRaft mode) for event streaming
- Redis 8 for read projections
- PostgreSQL 18 for write-side persistence
- Docker Compose (localhost-only, pinned immutable digests) for local development

## Code Guidelines
These are goals for changes, not guarantees about all existing code.

1. **Event Design**: Events should be immutable, strongly-typed, and contain all necessary data
2. **Service Isolation**: Write services never query read models; read services never write
3. **Idempotency**: All event handlers must be idempotent for replay scenarios
4. **Error Handling**: Use appropriate Spring Boot error handling patterns
5. **Testing**: Include unit tests for business logic and integration tests for APIs
6. **Configuration**: Use application.yml for configuration with environment-specific overrides

## Domain Rules
- Eligibility follows D-17 (`ROADMAP.md`): hard rules (organisation, status, grade, qualifications, work authorisation, catchment, booked overlap) and overridable soft preferences
- Booking states include OPEN, BOOKED, CANCELLED and COMPLETED; check which transitions are implemented
- Redis projections support fast reads but may lag or require recovery

## Development Workflow
1. Inspect the target environment before starting infrastructure; the Compose configuration uses fixed container names and ports.
2. Check build prerequisites. Use the repository's Gradle wrapper (Gradle 9.9.4) and Java 25 LTS.
3. Use synthetic data and isolated resources for local scenarios.
4. Run relevant tests where possible and report exact results and limitations.

When generating code, follow Spring Boot best practices, maintain CQRS separation, and ensure proper event handling patterns.
