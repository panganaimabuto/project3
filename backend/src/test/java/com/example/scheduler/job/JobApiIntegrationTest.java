package com.example.scheduler.job;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.scheduler.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/** End-to-end behaviour of the jobs API: authorization, validation, concurrency. */
class JobApiIntegrationTest extends AbstractIntegrationTest {

    private Map<String, Object> validJob(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "created by a test");
        body.put("jobType", "DELAYED_TASK");
        body.put("payload", Map.of("durationSeconds", 10, "steps", 5));
        body.put("scheduleType", "RECURRING");
        body.put("cronExpression", "0 30 18 * * MON-FRI");
        body.put("timezone", "Africa/Harare");
        return body;
    }

    private JsonNode createJob(String token, Map<String, Object> body) throws Exception {
        String response = mockMvc.perform(post("/api/v1/jobs")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response);
    }

    @Nested
    @DisplayName("Authorization boundaries")
    class Authorization {

        @Test
        void anonymousCallerIsRejected() throws Exception {
            mockMvc.perform(get("/api/v1/jobs"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.title").value("Unauthorized"))
                    .andExpect(jsonPath("$.correlationId").exists());
        }

        @Test
        void garbageTokenIsRejectedWithoutRevealingWhy() throws Exception {
            mockMvc.perform(get("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void viewerMayRead() throws Exception {
            mockMvc.perform(get("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isOk());
        }

        @Test
        void viewerMayNotCreate() throws Exception {
            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(validJob("viewer-attempt"))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.title").value("Forbidden"));
        }

        @Test
        void viewerIsRejectedBeforeTheBodyIsEvenValidated() throws Exception {
            // Authorization must be decided at the filter, ahead of @Valid.
            // Otherwise an invalid body from a VIEWER returns 400 with field-level
            // detail, handing an unauthorized role a map of the API.
            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void viewerMayNotTriggerARun() throws Exception {
            JsonNode job = createJob(adminToken(), validJob("viewer-cannot-run-me"));
            mockMvc.perform(post("/api/v1/jobs/" + job.get("id").asText() + "/run")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isForbidden());
        }

        @Test
        void viewerMayNotToggleOrDelete() throws Exception {
            JsonNode job = createJob(adminToken(), validJob("locked-down-job"));
            String id = job.get("id").asText();
            String viewer = viewerToken();

            mockMvc.perform(patch("/api/v1/jobs/" + id + "/enabled")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewer))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"enabled\":false}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(delete("/api/v1/jobs/" + id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewer)))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    @DisplayName("Creation and validation")
    class Creation {

        @Test
        void createsAJobAndComputesItsUpcomingRunsServerSide() throws Exception {
            JsonNode job = createJob(adminToken(), validJob("nightly-rollup"));

            org.assertj.core.api.Assertions.assertThat(job.get("upcomingRuns")).hasSize(5);
            org.assertj.core.api.Assertions
                    .assertThat(job.get("nextRunAt").asText()).isNotBlank();
            org.assertj.core.api.Assertions
                    .assertThat(job.get("version").asLong()).isZero();
        }

        @Test
        void appliesTheConfiguredDefaultTimezoneWhenNoneIsGiven() throws Exception {
            Map<String, Object> body = validJob("no-timezone-supplied");
            body.remove("timezone");

            JsonNode job = createJob(adminToken(), body);

            org.assertj.core.api.Assertions
                    .assertThat(job.get("timezone").asText()).isEqualTo("Africa/Harare");
        }

        @Test
        void rejectsAnInvalidCronWithFieldLevelDetail() throws Exception {
            Map<String, Object> body = validJob("bad-cron");
            body.put("cronExpression", "every tuesday please");

            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(
                            org.hamcrest.Matchers.containsString("six-field")));
        }

        @Test
        void rejectsAScheduleThatWouldFireTooOften() throws Exception {
            Map<String, Object> body = validJob("hammer-the-workers");
            body.put("cronExpression", "*/5 * * * * *");

            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(
                            org.hamcrest.Matchers.containsString("minimum supported interval")));
        }

        @Test
        void rejectsAPayloadThatDoesNotMatchTheJobType() throws Exception {
            Map<String, Object> body = validJob("wrong-payload");
            body.put("payload", Map.of("durationSeconds", 99_999, "steps", 5));

            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void reportsMissingFieldsAsStructuredValidationErrors() throws Exception {
            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.title").value("Validation failed"))
                    .andExpect(jsonPath("$.errors").isArray())
                    .andExpect(jsonPath("$.errors[0].field").exists());
        }

        @Test
        void rejectsADuplicateName() throws Exception {
            String token = adminToken();
            createJob(token, validJob("only-one-of-me"));

            mockMvc.perform(post("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(validJob("only-one-of-me"))))
                    .andExpect(status().isConflict());
        }
    }

    @Nested
    @DisplayName("Concurrent edits")
    class OptimisticLocking {

        @Test
        void aStaleUpdateIsRejectedRatherThanSilentlyOverwriting() throws Exception {
            String token = adminToken();
            JsonNode job = createJob(token, validJob("contended-job"));
            String id = job.get("id").asText();

            Map<String, Object> update = new HashMap<>();
            update.put("name", "contended-job");
            update.put("description", "first writer wins");
            update.put("payload", Map.of("durationSeconds", 20, "steps", 4));
            update.put("scheduleType", "RECURRING");
            update.put("cronExpression", "0 0 9 * * MON-FRI");
            update.put("timezone", "Africa/Harare");
            update.put("version", 0);

            // First writer succeeds and the version moves on.
            mockMvc.perform(put("/api/v1/jobs/" + id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(update)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.version").value(1));

            // Second writer still holds version 0 and must be told so.
            update.put("description", "second writer must not clobber");
            mockMvc.perform(put("/api/v1/jobs/" + id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(update)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.title").value("Stale version"))
                    .andExpect(jsonPath("$.errors[0].field").value("version"));
        }
    }

    @Nested
    @DisplayName("Reads")
    class Reads {

        @Test
        void unknownIdIsNotFound() throws Exception {
            mockMvc.perform(get("/api/v1/jobs/" + UUID.randomUUID())
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.title").value("Not found"));
        }

        @Test
        void listIsPagedWithAStableEnvelope() throws Exception {
            String token = adminToken();
            createJob(token, validJob("paged-job-a"));
            createJob(token, validJob("paged-job-b"));

            mockMvc.perform(get("/api/v1/jobs?page=0&size=1")
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").isArray())
                    .andExpect(jsonPath("$.content.length()").value(1))
                    .andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(1))
                    .andExpect(jsonPath("$.totalElements").exists())
                    .andExpect(jsonPath("$.totalPages").exists());
        }

        @Test
        void aDeletedJobDisappearsFromReadsButFreesItsName() throws Exception {
            String token = adminToken();
            String id = createJob(token, validJob("recyclable-name")).get("id").asText();

            mockMvc.perform(delete("/api/v1/jobs/" + id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isNoContent());

            mockMvc.perform(get("/api/v1/jobs/" + id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isNotFound());

            // The partial unique index only covers live rows, so the name is reusable.
            createJob(token, validJob("recyclable-name"));
        }

        @Test
        void everyResponseCarriesACorrelationIdForLogTracing() throws Exception {
            mockMvc.perform(get("/api/v1/jobs")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("X-Correlation-Id"));
        }
    }

    @Nested
    @DisplayName("Deterministic schedule preview")
    class Preview {

        @Test
        void previewsTheNextRunsInTheRequestedZone() throws Exception {
            mockMvc.perform(get("/api/v1/schedules/preview")
                            .param("cronExpression", "0 30 18 * * MON-FRI")
                            .param("timezone", "Africa/Harare")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.timezone").value("Africa/Harare"))
                    .andExpect(jsonPath("$.upcomingRuns.length()").value(5));
        }

        @Test
        void defaultsToCatWhenNoZoneIsSupplied() throws Exception {
            mockMvc.perform(get("/api/v1/schedules/preview")
                            .param("cronExpression", "0 0 9 * * *")
                            .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.timezone").value("Africa/Harare"));
        }
    }
}
