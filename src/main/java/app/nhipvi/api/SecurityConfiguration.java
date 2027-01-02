package app.nhipvi.api;

import java.time.Instant;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class SecurityConfiguration {
    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain push(HttpSecurity http,
            @Value("${PLAY_PUSH_AUDIENCE:}") String audience,
            @Value("${PLAY_PUSH_EMAIL:}") String email) throws Exception {
        http.securityMatcher(PlayNotifications.PATH)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.disable());
        if (audience.isBlank() && email.isBlank())
            return http.authorizeHttpRequests(a -> a.anyRequest().denyAll()).build();
        if (!audience.startsWith("https://") || !audience.endsWith(PlayNotifications.PATH)
                || !email.endsWith(".iam.gserviceaccount.com"))
            throw new IllegalArgumentException("Invalid Play push settings");
        var decoder = NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs").build();
        decoder.setJwtValidator(pushValidator(audience,email));
        return http.authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.POST,PlayNotifications.PATH).authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder))).build();
    }

    static OAuth2TokenValidator<Jwt> pushValidator(String audience, String email) {
        return new DelegatingOAuth2TokenValidator<>(validator(audience), token ->
            email.equals(token.getClaimAsString("email")) && Boolean.TRUE.equals(token.getClaim("email_verified"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token")));
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.disable()) // Bearer only. No cookies or browser sessions.
            .authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.POST, DemoController.PATH).permitAll()
                .requestMatchers(HttpMethod.GET, "/v1/me").authenticated()
                .requestMatchers(HttpMethod.POST, "/v1/me").authenticated()
                .requestMatchers(HttpMethod.POST, AssistantController.PATH).authenticated()
                .requestMatchers(HttpMethod.POST, "/v1/me/play").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/v1/me").authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o.jwt(j -> {}))
            .build();
    }

    @Bean
    JwtDecoder decoder(@Value("${nhipvi.google-audience}") String audience) {
        if (audience.isBlank() || !audience.endsWith(".apps.googleusercontent.com")) {
            throw new IllegalArgumentException("Missing Google Web client ID");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder
            .withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs").build();
        decoder.setJwtValidator(validator(audience));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> validator(String audience) {
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(), jwt -> {
            String issuer = jwt.getClaimAsString("iss");
            String subject = jwt.getSubject();
            boolean valid = issuer != null && Set.of("https://accounts.google.com", "accounts.google.com").contains(issuer)
                && jwt.getAudience() != null && jwt.getAudience().equals(java.util.List.of(audience))
                && subject != null && !subject.isBlank() && subject.length() <= 255
                && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(Instant.now())
                && jwt.getIssuedAt() != null && !jwt.getIssuedAt().isAfter(Instant.now().plusSeconds(60));
            return valid ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        });
    }
}
