package com.healthcare.staffing.devauth;

import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.web.SecurityFilterChain;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.UUID;

/**
 * Local-only Spring Security 7 OAuth2 Authorization Server configuration per ADR-0001.
 * Issues ephemeral RS256-signed M2M {@code client_credentials} tokens and exposes OIDC/JWKS
 * discovery endpoints strictly under the {@code local} profile.
 */
@Configuration
@Profile("local")
public class DevAuthorizationServerConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain authorizationServerSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .oauth2AuthorizationServer((authorizationServer) -> {
                    authorizationServer.oidc(Customizer.withDefaults());
                    http.securityMatcher(authorizationServer.getEndpointsMatcher());
                })
                .authorizeHttpRequests((authorize) -> authorize.anyRequest().authenticated())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement((session) -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain devApiSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement((session) -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests((authorize) -> authorize
                        .requestMatchers(HttpMethod.POST, "/dev/tokens").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().denyAll());
        return http.build();
    }

    @Bean
    public RegisteredClientRepository registeredClientRepository(
            @Value("${sanitas.dev-auth.orchestrator-client-id}") String orchestratorClientId,
            @Value("${sanitas.dev-auth.orchestrator-client-secret}") String orchestratorClientSecret,
            @Value("${sanitas.dev-auth.reconciler-client-id}") String reconcilerClientId,
            @Value("${sanitas.dev-auth.reconciler-client-secret}") String reconcilerClientSecret,
            @Value("${sanitas.dev-auth.invitation-client-id}") String invitationClientId,
            @Value("${sanitas.dev-auth.invitation-client-secret}") String invitationClientSecret) {
        TokenSettings tokenSettings = TokenSettings.builder()
                .accessTokenTimeToLive(Duration.ofMinutes(15))
                .build();

        RegisteredClient orchestratorClient = RegisteredClient.withId("sanitas-orchestrator")
                .clientId(orchestratorClientId)
                .clientSecret(ensureEncodedSecret(orchestratorClientSecret))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope(SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE)
                .tokenSettings(tokenSettings)
                .build();

        RegisteredClient reconcilerClient = RegisteredClient.withId("sanitas-reconciler")
                .clientId(reconcilerClientId)
                .clientSecret(ensureEncodedSecret(reconcilerClientSecret))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope(SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .tokenSettings(tokenSettings)
                .build();

        RegisteredClient invitationClient = RegisteredClient.withId("sanitas-invitation")
                .clientId(invitationClientId)
                .clientSecret(ensureEncodedSecret(invitationClientSecret))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
                .scope(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK)
                .tokenSettings(tokenSettings)
                .build();

        return new InMemoryRegisteredClientRepository(orchestratorClient, reconcilerClient, invitationClient);
    }

    @Bean
    public AuthorizationServerSettings authorizationServerSettings(
            @Value("${sanitas.dev-auth.issuer}") String issuer) {
        return AuthorizationServerSettings.builder()
                .issuer(issuer)
                .build();
    }

    @Bean
    public KeyPair devAuthRsaKeyPair() {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            return keyPairGenerator.generateKeyPair();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to generate ephemeral 2048-bit RSA keypair", ex);
        }
    }

    @Bean
    public JWKSource<SecurityContext> jwkSource(KeyPair devAuthRsaKeyPair) {
        RSAPublicKey publicKey = (RSAPublicKey) devAuthRsaKeyPair.getPublic();
        RSAPrivateKey privateKey = (RSAPrivateKey) devAuthRsaKeyPair.getPrivate();
        RSAKey rsaKey = new RSAKey.Builder(publicKey)
                .privateKey(privateKey)
                .keyID(UUID.randomUUID().toString())
                .build();
        return new ImmutableJWKSet<>(new JWKSet(rsaKey));
    }

    @Bean
    public JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwkSource) {
        return new NimbusJwtEncoder(jwkSource);
    }

    @Bean
    public JwtDecoder jwtDecoder(KeyPair devAuthRsaKeyPair) {
        return NimbusJwtDecoder.withPublicKey((RSAPublicKey) devAuthRsaKeyPair.getPublic()).build();
    }

    private static String ensureEncodedSecret(String rawSecret) {
        if (rawSecret == null || rawSecret.isBlank()) {
            throw new IllegalStateException("dev-auth-server OAuth2 client secret must not be blank");
        }
        return rawSecret.startsWith("{") ? rawSecret : "{noop}" + rawSecret;
    }
}
