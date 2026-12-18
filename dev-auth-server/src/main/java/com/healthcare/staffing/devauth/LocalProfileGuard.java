package com.healthcare.staffing.devauth;

import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * Fail-closed startup guard ensuring {@code dev-auth-server} can only run under the
 * {@code local} synthetic development profile and bound strictly to a loopback address.
 */
@Component
public class LocalProfileGuard {

    private static final String REQUIRED_PROFILE = "local";
    private static final Set<String> ALLOWED_PROFILES = Set.of("local", "test");
    private static final Set<String> ALLOWED_LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "localhost", "::1");

    private final Environment environment;

    public LocalProfileGuard(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void validate() {
        String[] activeProfiles = environment.getActiveProfiles();
        boolean localProfileActive = Arrays.stream(activeProfiles)
                .anyMatch(REQUIRED_PROFILE::equals);
        if (!localProfileActive) {
            throw new IllegalStateException(
                    "dev-auth-server is strictly restricted to the 'local' synthetic development profile; "
                            + "use Keycloak or an external OIDC provider outside local dev");
        }
        boolean hasDisallowedProfile = Arrays.stream(activeProfiles)
                .anyMatch(profile -> !ALLOWED_PROFILES.contains(profile));
        if (hasDisallowedProfile) {
            throw new IllegalStateException(
                    "dev-auth-server cannot run alongside non-local active profiles "
                            + Arrays.toString(activeProfiles)
                            + "; use Keycloak or an external OIDC provider outside local dev");
        }

        String serverAddress = environment.getProperty("server.address");
        String normalizedAddress = serverAddress == null ? "" : serverAddress.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_LOOPBACK_ADDRESSES.contains(normalizedAddress)) {
            throw new IllegalStateException(
                    "dev-auth-server must bind only to a loopback address (127.0.0.1, localhost, or ::1); "
                            + "configured server.address='" + serverAddress + "' is rejected");
        }
    }
}
