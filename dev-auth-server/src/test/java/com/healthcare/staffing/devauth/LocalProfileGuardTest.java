package com.healthcare.staffing.devauth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalProfileGuardTest {

    @Test
    void rejectsStartupWhenLocalProfileIsMissing() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.address", "127.0.0.1");

        LocalProfileGuard guard = new LocalProfileGuard(environment);

        IllegalStateException ex = assertThrows(IllegalStateException.class, guard::validate);
        assertTrue(ex.getMessage().contains("'local'"));
    }

    @Test
    void rejectsStartupWhenOnlyNonLocalProfileIsActive() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.address", "127.0.0.1");
        environment.setActiveProfiles("prod");

        LocalProfileGuard guard = new LocalProfileGuard(environment);

        IllegalStateException ex = assertThrows(IllegalStateException.class, guard::validate);
        assertTrue(ex.getMessage().contains("'local'"));
    }

    @Test
    void rejectsStartupWhenLocalIsCombinedWithNonLocalProfile() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.address", "127.0.0.1");
        environment.setActiveProfiles("local", "prod");

        LocalProfileGuard guard = new LocalProfileGuard(environment);

        IllegalStateException ex = assertThrows(IllegalStateException.class, guard::validate);
        assertTrue(ex.getMessage().contains("prod"));
    }

    @Test
    void rejectsStartupWhenServerAddressIsWildcardOrNonLoopback() {
        MockEnvironment wildcardEnv = new MockEnvironment()
                .withProperty("server.address", "0.0.0.0");
        wildcardEnv.setActiveProfiles("local");

        IllegalStateException wildcardEx = assertThrows(
                IllegalStateException.class,
                new LocalProfileGuard(wildcardEnv)::validate);
        assertTrue(wildcardEx.getMessage().contains("0.0.0.0"));

        MockEnvironment unsetAddressEnv = new MockEnvironment();
        unsetAddressEnv.setActiveProfiles("local");
        assertThrows(IllegalStateException.class, new LocalProfileGuard(unsetAddressEnv)::validate);

        MockEnvironment lanEnv = new MockEnvironment()
                .withProperty("server.address", "192.168.1.10");
        lanEnv.setActiveProfiles("local");
        assertThrows(IllegalStateException.class, new LocalProfileGuard(lanEnv)::validate);
    }

    @Test
    void allowsStartupWhenLocalProfileAndLoopbackAddressAreConfigured() {
        for (String loopback : new String[]{"127.0.0.1", "localhost", "::1"}) {
            MockEnvironment environment = new MockEnvironment()
                    .withProperty("server.address", loopback);
            environment.setActiveProfiles("local");

            assertDoesNotThrow(() -> new LocalProfileGuard(environment).validate());
        }
    }
}
