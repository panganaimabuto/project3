package com.example.scheduler;

import com.example.scheduler.auth.Role;
import com.example.scheduler.auth.User;
import com.example.scheduler.auth.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Base for tests that need the real thing.
 *
 * <p>A real PostgreSQL container, because every interesting bug in this project is
 * a concurrency bug and none of them reproduce on H2. Flyway runs the actual
 * migrations, so the tests also prove the schema applies cleanly from scratch.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
public abstract class AbstractIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17-alpine");

    protected static final String ADMIN_USERNAME = "test-admin";
    protected static final String VIEWER_USERNAME = "test-viewer";
    protected static final String PASSWORD = "test-password";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void seedAccounts() {
        if (users.findByUsername(ADMIN_USERNAME).isEmpty()) {
            users.save(new User(ADMIN_USERNAME, passwordEncoder.encode(PASSWORD),
                    Role.ADMIN, Instant.now()));
        }
        if (users.findByUsername(VIEWER_USERNAME).isEmpty()) {
            users.save(new User(VIEWER_USERNAME, passwordEncoder.encode(PASSWORD),
                    Role.VIEWER, Instant.now()));
        }
    }

    /** Logs in through the real endpoint, so the token path is exercised too. */
    protected String tokenFor(String username) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of("username", username, "password", PASSWORD));

        String response = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .post("/api/v1/auth/login")
                                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .status().isOk())
                .andReturn().getResponse().getContentAsString();

        return objectMapper.readTree(response).get("token").asText();
    }

    protected String adminToken() throws Exception {
        return tokenFor(ADMIN_USERNAME);
    }

    protected String viewerToken() throws Exception {
        return tokenFor(VIEWER_USERNAME);
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }
}
