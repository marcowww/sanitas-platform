package com.healthcare.staffing.devauth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Local-only synthetic user JWT minting endpoint for Phase 1 local development.
 * Emits only ADR-0001 user claims ({@code roles}, {@code org_id}, {@code facility_ids},
 * {@code carer_id}) and never grants internal M2M scopes ({@code internal:*}).
 */
@RestController
@Profile("local")
@RequestMapping("/dev")
public class DevTokenController {

    private static final int DEFAULT_EXPIRES_IN_SECONDS = 3600;
    private static final int MIN_EXPIRES_IN_SECONDS = 60;
    private static final int MAX_EXPIRES_IN_SECONDS = 86400;

    private static final Set<String> ALLOWED_USER_ROLES = Set.of(
            SanitasJwtClaims.ROLE_ORG_ADMIN,
            SanitasJwtClaims.ROLE_FACILITY_MANAGER,
            SanitasJwtClaims.ROLE_CARER,
            SanitasJwtClaims.ROLE_VERIFIER
    );

    private final JwtEncoder jwtEncoder;
    private final String issuer;

    public DevTokenController(
            JwtEncoder jwtEncoder,
            @Value("${sanitas.dev-auth.issuer}") String issuer) {
        this.jwtEncoder = jwtEncoder;
        this.issuer = issuer;
    }

    @PostMapping(
            path = "/tokens",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public DevTokenResponse mintSyntheticUserToken(@Valid @RequestBody DevTokenRequest request) {
        List<String> validatedRoles = validateAndNormalizeRoles(request.roles());

        long ttlSeconds = request.expiresInSeconds() != null
                ? request.expiresInSeconds()
                : DEFAULT_EXPIRES_IN_SECONDS;
        if (ttlSeconds < MIN_EXPIRES_IN_SECONDS || ttlSeconds > MAX_EXPIRES_IN_SECONDS) {
            throw new DomainValidationException(
                    "expiresInSeconds must be between " + MIN_EXPIRES_IN_SECONDS + " and " + MAX_EXPIRES_IN_SECONDS);
        }

        String subject = (request.sub() == null || request.sub().isBlank())
                ? UUID.randomUUID().toString()
                : request.sub().trim();

        Instant issuedAt = Instant.now();
        Instant expiresAt = issuedAt.plusSeconds(ttlSeconds);

        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(subject)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .claim(SanitasJwtClaims.CLAIM_ROLES, validatedRoles);

        if (request.orgId() != null) {
            claimsBuilder.claim(SanitasJwtClaims.CLAIM_ORG_ID, request.orgId().toString());
        }
        if (request.facilityIds() != null && !request.facilityIds().isEmpty()) {
            List<String> facilityIdStrings = validateFacilityIds(request.facilityIds());
            claimsBuilder.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, facilityIdStrings);
        }
        if (request.carerId() != null) {
            claimsBuilder.claim(SanitasJwtClaims.CLAIM_CARER_ID, request.carerId().toString());
        }

        JwsHeader jwsHeader = JwsHeader.with(SignatureAlgorithm.RS256).build();
        String tokenValue = jwtEncoder
                .encode(JwtEncoderParameters.from(jwsHeader, claimsBuilder.build()))
                .getTokenValue();

        return new DevTokenResponse(tokenValue, "Bearer", ttlSeconds);
    }

    private static List<String> validateAndNormalizeRoles(List<String> requestedRoles) {
        if (requestedRoles == null || requestedRoles.isEmpty()) {
            throw new DomainValidationException("roles must contain at least one allowed role");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String rawRole : requestedRoles) {
            if (rawRole == null || rawRole.isBlank()) {
                throw new DomainValidationException("Role entries must not be blank");
            }
            String candidate = rawRole.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_USER_ROLES.contains(candidate)) {
                throw new DomainValidationException(
                        "Unsupported role '" + rawRole.trim()
                                + "'; allowed roles are ORG_ADMIN, FACILITY_MANAGER, CARER, VERIFIER");
            }
            normalized.add(candidate);
        }
        return List.copyOf(normalized);
    }

    private static List<String> validateFacilityIds(List<UUID> facilityIds) {
        Set<String> normalized = new LinkedHashSet<>();
        for (UUID facilityId : facilityIds) {
            if (facilityId == null) {
                throw new DomainValidationException("facilityIds must not contain null entries");
            }
            normalized.add(facilityId.toString());
        }
        return List.copyOf(normalized);
    }

    public record DevTokenRequest(
            @Size(max = 128, message = "sub must be at most 128 characters")
            String sub,
            @NotEmpty(message = "roles must contain at least one allowed role")
            List<String> roles,
            UUID orgId,
            List<UUID> facilityIds,
            UUID carerId,
            @Min(value = MIN_EXPIRES_IN_SECONDS, message = "expiresInSeconds must be at least 60")
            @Max(value = MAX_EXPIRES_IN_SECONDS, message = "expiresInSeconds must be at most 86400")
            Integer expiresInSeconds
    ) {
    }

    public record DevTokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn
    ) {
    }
}
