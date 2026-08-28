package com.example.scheduler.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request/response models for the authentication endpoints. */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 128) String password) {
    }

    @Schema(description = "Issued access token and the caller's effective role")
    public record LoginResponse(
            String token,
            String tokenType,
            long expiresInSeconds,
            String username,
            Role role) {
    }

    public record MeResponse(String username, Role role) {
    }
}
