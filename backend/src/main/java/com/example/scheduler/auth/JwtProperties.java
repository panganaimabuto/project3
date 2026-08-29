package com.example.scheduler.auth;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * JWT settings. There is deliberately no default secret: the application must
 * refuse to start rather than sign tokens with a value that is in the repository.
 */
@Validated
@ConfigurationProperties(prefix = "app.jwt")
public record JwtProperties(
        @NotBlank(message = "JWT_SECRET must be set")
        @Size(min = 32, message = "JWT_SECRET must be at least 32 bytes for HS256")
        String secret,

        @Min(1)
        int expiryHours) {

    /**
     * Trims the signing secret.
     *
     * <p>Same reason as the demo passwords: a stray carriage return from a
     * CRLF .env would change the key. That alone still signs and verifies
     * consistently, so it would not break login -- but it would silently
     * invalidate every token the moment the file was rewritten with different
     * line endings, which is a confusing way to be logged out.
     */
    public JwtProperties {
        secret = secret == null ? null : secret.strip();
    }
}
