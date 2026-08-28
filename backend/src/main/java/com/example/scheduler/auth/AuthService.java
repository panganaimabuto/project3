package com.example.scheduler.auth;

import com.example.scheduler.auth.AuthDtos.LoginRequest;
import com.example.scheduler.auth.AuthDtos.LoginResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    /**
     * Verifies credentials and issues a token.
     *
     * <p>Unknown user and wrong password produce the same exception and the same
     * timing profile (the encoder still runs), so the endpoint cannot be used to
     * enumerate accounts.
     */
    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        var user = users.findByUsername(request.username()).orElse(null);
        String hash = user != null
                ? user.getPasswordHash()
                // A real BCrypt hash of a value nobody has, to keep timing even.
                : "$2a$12$Cn.eXe0ZM2cCTfMLZ7HrPeC0BJZ2ZQ0N8pDGZ9WQe0k0zqYt2Kk6y";

        if (!passwordEncoder.matches(request.password(), hash) || user == null) {
            log.info("Failed login attempt for username={}", request.username());
            throw new BadCredentialsException("Invalid username or password");
        }

        log.info("Successful login username={} role={}", user.getUsername(), user.getRole());
        return new LoginResponse(
                jwtService.issue(user),
                "Bearer",
                jwtService.expiry().toSeconds(),
                user.getUsername(),
                user.getRole());
    }
}
