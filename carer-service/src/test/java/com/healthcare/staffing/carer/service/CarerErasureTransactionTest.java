package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerIdempotencyRecordRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.events.carer.CarerDeleted;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies real transaction rollback behaviour on {@link CarerService#deleteCarer}:
 * if publishing {@link CarerDeleted} to Kafka fails, the DB deletion rolls back so the
 * carer record stays intact and the caller can safely retry (F3).
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:carer_erasure_tx_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CarerErasureTransactionTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired
    private CarerRepository carerRepository;

    @Autowired
    private CarerAvailabilityBlockRepository availabilityBlockRepository;

    @Autowired
    private CarerIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void tearDown() {
        transactionTemplate.executeWithoutResult(status -> {
            availabilityBlockRepository.deleteAll();
            idempotencyRecordRepository.deleteAll();
            carerRepository.deleteAll();
        });
    }

    @Test
    void failedCarerDeletedPublishRollsBackDbDeleteSoCallerCanRetry() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("admin-erasure-tx")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());

        UUID carerId = transactionTemplate.execute(status -> {
            Carer created = carerService.createCarer(
                    admin, null, "Rollback", "Target", "rollback.target@example.test", "+440000000077",
                    "London", "RN", List.of("BLS"), "CITIZEN", 30);
            return created.getId();
        });
        assertNotNull(carerId);

        // Attempt 1: Kafka publish fails -> throws 503 and rolls back DB deletion
        when(kafkaTemplate.send(eq("carer-events"), eq(carerId.toString()), any(CarerDeleted.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("Kafka broker unreachable")));

        DownstreamServiceException publishFailure = assertThrows(DownstreamServiceException.class, () ->
                transactionTemplate.executeWithoutResult(status -> carerService.deleteCarer(admin, carerId)));
        assertEquals(503, publishFailure.getStatusCode());

        // Carer row is STILL present in DB because the transaction rolled back
        assertTrue(carerRepository.findById(carerId).isPresent(),
                "Carer must remain in DB after failed CarerDeleted publish so caller can retry");

        // Attempt 2: Kafka recovers -> retry succeeds and commits deletion
        when(kafkaTemplate.send(eq("carer-events"), eq(carerId.toString()), any(CarerDeleted.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        transactionTemplate.executeWithoutResult(status -> carerService.deleteCarer(admin, carerId));
        assertTrue(carerRepository.findById(carerId).isEmpty());
    }
}
