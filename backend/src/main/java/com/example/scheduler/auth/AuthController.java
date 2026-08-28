package com.example.scheduler.auth;

import com.example.scheduler.auth.AuthDtos.LoginRequest;
import com.example.scheduler.auth.AuthDtos.LoginResponse;
import com.example.scheduler.auth.AuthDtos.MeResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
public class AuthController {

    private final AuthService authService;
    private final UserRepository users;

    public AuthController(AuthService authService, UserRepository users) {
        this.authService = authService;
        this.users = users;
    }

    @PostMapping("/login")
    @SecurityRequirements
    @Operation(summary = "Exchange username and password for an access token")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    @GetMapping("/me")
    @Operation(summary = "Return the authenticated caller and their role")
    public ResponseEntity<MeResponse> me(Principal principal) {
        return users.findByUsername(principal.getName())
                .map(u -> ResponseEntity.ok(new MeResponse(u.getUsername(), u.getRole())))
                .orElseGet(() -> ResponseEntity.status(401).build());
    }
}
