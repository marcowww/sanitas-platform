package com.healthcare.staffing.shared.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts a validated OIDC {@link Jwt} into a {@link JwtAuthenticationToken}
 * carrying {@code ROLE_<role>} authorities from {@code roles} and {@code SCOPE_<scope>}
 * authorities from {@code scope}/{@code scp}.
 */
public class SanitasJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        for (String role : SanitasJwtClaims.extractRoles(jwt)) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        for (String scope : SanitasJwtClaims.extractScopes(jwt)) {
            authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope));
        }
        return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }
}
